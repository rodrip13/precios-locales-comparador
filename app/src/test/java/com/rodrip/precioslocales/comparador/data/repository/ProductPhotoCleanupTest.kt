package com.rodrip.precioslocales.comparador.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.data.local.AppDatabase
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

/**
 * Al borrar un producto se borra su foto de `filesDir/images` (#10).
 *
 * La foto es un archivo propio de la app: si no se borra queda huérfana en el
 * disco para siempre. Pero el borrado tiene que ser quirúrgico: nunca se toca
 * un `content://`, nunca una URL y nunca un archivo de otra parte del
 * dispositivo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ProductPhotoCleanupTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var repository: MainRepository
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dispatcher.asExecutor())
            .setTransactionExecutor(dispatcher.asExecutor())
            .build()
        repository = MainRepository(
            context = context,
            storeDao = db.localComercialDao(),
            productDao = db.productoDao(),
            priceDao = db.registroPrecioDao()
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun imagesDir(): File = File(context.filesDir, "images").apply { mkdirs() }

    private suspend fun guardarProducto(photoUri: String?): Producto {
        val id = db.productoDao().insertProduct(
            Producto(
                barcode = null,
                name = "Leche",
                weightQuantity = "1L",
                photoUri = photoUri
            )
        )
        return db.productoDao().getProductById(id)!!
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 1) La foto local se borra junto con el producto
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun al_borrar_el_producto_se_borra_su_foto_de_files_dir() = runTest {
        val foto = File(imagesDir(), "prod_${UUID.randomUUID()}.jpg").apply { writeText("bytes") }
        val producto = guardarProducto(foto.absolutePath)
        assertTrue("el archivo tiene que estar antes de borrar", foto.exists())

        repository.deleteProduct(producto)

        assertFalse("la foto tiene que quedar borrada", foto.exists())
        assertNull("el producto tiene que estar borrado", db.productoDao().getProductById(producto.id))
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2) Con un content:// o una URL no se borra nada raro
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun no_se_toca_nada_si_la_foto_es_un_content_uri() = runTest {
        // Un archivo propio pero FUERA de la carpeta de imágenes: no se toca.
        val ajeno = File(context.filesDir, "no-tocar.txt").apply { writeText("no me borres") }
        val producto = guardarProducto("content://media/external/images/media/42")

        repository.deleteProduct(producto)

        assertNull("el producto se borra igual", db.productoDao().getProductById(producto.id))
        assertTrue("no se borra nada fuera de filesDir/images", ajeno.exists())
    }

    @Test
    fun no_se_toca_nada_si_la_foto_es_una_url() = runTest {
        val ajeno = File(context.filesDir, "tampoco-tocar.txt").apply { writeText("no me borres") }
        val producto = guardarProducto("https://res.cloudinary.com/precios/foto.jpg")

        repository.deleteProduct(producto)

        assertNull("el producto se borra igual", db.productoDao().getProductById(producto.id))
        assertTrue("una URL no es un archivo: no se borra nada", ajeno.exists())
    }

    @Test
    fun no_se_toca_nada_si_la_foto_esta_fuera_de_la_carpeta_de_imagenes() = runTest {
        val fuera = File(context.filesDir, "otra-carpeta/foto.jpg").apply {
            parentFile?.mkdirs()
            writeText("no me borres")
        }
        val producto = guardarProducto(fuera.absolutePath)

        repository.deleteProduct(producto)

        assertNull("el producto se borra igual", db.productoDao().getProductById(producto.id))
        assertTrue("solo se borra lo que está en filesDir/images", fuera.exists())
    }

    @Test
    fun no_se_toca_nada_si_el_producto_no_tiene_foto() = runTest {
        val producto = guardarProducto(null)

        repository.deleteProduct(producto)

        assertNull("el producto se borra igual", db.productoDao().getProductById(producto.id))
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3) Si el archivo no se puede borrar, el producto se borra igual
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun el_producto_se_borra_igual_si_el_archivo_no_se_puede_borrar() = runTest {
        // Una carpeta con contenido no se puede borrar con delete(): el archivo
        // no se puede eliminar, pero el producto se tiene que ir igual.
        val foto = File(imagesDir(), "prod_${UUID.randomUUID()}.jpg").apply {
            mkdirs()
            File(this, "contenido.txt").writeText("x")
        }
        val producto = guardarProducto(foto.absolutePath)

        repository.deleteProduct(producto)

        assertNull("el producto se borra igual", db.productoDao().getProductById(producto.id))
        assertTrue("el archivo sigue ahí (no se pudo borrar)", foto.exists())
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 4) Al guardar, un content:// de galería nunca llega a la base
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun al_guardar_no_se_persiste_un_content_uri_de_galeria() = runTest {
        val id = repository.insertProduct(
            Producto(
                barcode = null,
                name = "Leche",
                weightQuantity = "1L",
                photoUri = "content://media/external/images/media/42"
            )
        )

        val guardado = db.productoDao().getProductById(id)
        assertNotNull(guardado)
        assertNull(
            "un content:// de galería no se puede persistir: es un permiso revocable",
            guardado?.photoUri
        )
    }
}
