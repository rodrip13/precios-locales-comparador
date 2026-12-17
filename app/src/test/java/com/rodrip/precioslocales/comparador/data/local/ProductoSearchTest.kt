package com.rodrip.precioslocales.comparador.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.data.local.dao.ProductoDao
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.repository.MainRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Tests de la busqueda por nombre y codigo de barras (WS-5, issue #12).
 */
@RunWith(RobolectricTestRunner::class)
class ProductoSearchTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: MainRepository

    @Before
    fun setUp() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.CALLBACK)
            .build()

        db.productoDao().insertProduct(
            Producto(
                barcode = "7790123456789",
                name = "Leche Entera 1L",
                weightQuantity = "1 L",
                photoUri = null
            )
        )
        db.productoDao().insertProduct(
            Producto(
                barcode = "",
                name = "Limón en lata",
                weightQuantity = "400 g",
                photoUri = null
            )
        )
        db.productoDao().insertProduct(
            Producto(
                barcode = null,
                name = "Yogur Natural",
                weightQuantity = "1 L",
                photoUri = null
            )
        )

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
    }

    @Test
    fun buscaPorNombre() = runBlocking {
        val names = repository.searchProducts("Leche").first().map { it.name }
        assertEquals(listOf("Leche Entera 1L"), names)
    }

    @Test
    fun elNombreSeBuscaSinMayusculas() = runBlocking {
        // El LIKE de SQLite ya ignora mayusculas para ASCII.
        val names = repository.searchProducts("leche").first().map { it.name }
        assertEquals(listOf("Leche Entera 1L"), names)
    }

    @Test
    fun elNombreSeBuscaSinAcentos() = runBlocking {
        // "limon" tiene que encontrar "Limón": el LIKE de SQLite no compara
        // acentos, asi que la pasada en memoria es la que lo resuelve.
        val names = repository.searchProducts("limon").first().map { it.name }
        assertEquals(listOf("Limón en lata"), names)

        val conAcento = repository.searchProducts("limón").first().map { it.name }
        assertEquals(listOf("Limón en lata"), conAcento)
    }

    @Test
    fun buscaPorCodigoDeBarras() = runBlocking {
        val names = repository.searchProducts("7790123456789").first().map { it.name }
        assertEquals(listOf("Leche Entera 1L"), names)
    }

    @Test
    fun laQueryDeBarcodeLlevaLosTerminosDelIndiceParcial() {
        // El indice `index_products_barcode` es PARCIAL (`WHERE barcode IS NOT NULL
        // AND barcode != ''`) y SQLite solo lo usa si el WHERE de la consulta
        // incluye esa condicion. Si alguien saca los terminos, la consulta por
        // barcode pasa a hacer full scan sin que nada falle.
        //
        // OJO: en los tests no se puede comprobar con EXPLAIN QUERY PLAN que el
        // planner elige el indice: el SQLite de Robolectric es el 3.8.7 y esa
        // version no usa indices parciales ni aunque se le fuerce con
        // `INDEXED BY` (da "no query solution"). En un dispositivo real
        // (minSdk 29, SQLite 3.28+) el indice si se usa.
        listOf(
            ProductoDao.SEARCH_BY_NAME_OR_BARCODE,
            ProductoDao.SEARCH_BY_NAME_OR_BARCODE_LIMITED
        ).forEach { query ->
            assertTrue(
                "la query no lleva el termino del indice parcial: $query",
                query.contains("barcode IS NOT NULL")
            )
            assertTrue(
                "la query no lleva el termino del indice parcial: $query",
                query.contains("barcode != ''")
            )
        }
    }
}
