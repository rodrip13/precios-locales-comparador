package com.rodrip.precioslocales.comparador.ui.products

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.R
import com.rodrip.precioslocales.comparador.data.local.AppDatabase
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.ui.UiMessage
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.repository.MainRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Comportamiento de `saveProductWithPrice` (#5 y #8).
 *
 * Corre contra una base Room en memoria: los DAOs son los de verdad, así que el índice
 * único de barcode también está activo (y el test se rompe si el chequeo de colisión
 * deja de estar).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ProductViewModelSaveTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var repository: MainRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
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

    private suspend fun crearLocal(): Long =
        db.localComercialDao().insertStore(
            LocalComercial(
                name = "Tienda",
                address = "Dir 123",
                hours = "9-21",
                latitude = -34.90,
                longitude = -56.16,
                department = "Montevideo",
                localidad = "Centro"
            )
        )

    // ────────────────────────────────────────────────────────────────────────────
    // 1) Editar preserva los metadatos (remoteId, remotePhotoUrl, createdAt)
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun editar_preserva_remoteId_foto_remota_y_createdAt() = runTest {
        val storeId = crearLocal()
        val id = db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche",
                weightQuantity = "1L",
                photoUri = null,
                createdAt = 1234L,
                remoteId = "remote-abc",
                remotePhotoUrl = "https://cloudinary/foto.jpg"
            )
        )

        val viewModel = ProductViewModel(repository)
        var error: UiMessage? = null
        var guardado = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = id,
            barcode = " 111 ",
            name = "Leche editada",
            weightQuantity = "1L",
            photoUri = "file:///local/leche.jpg",
            price = 25.0,
            onError = { error = it },
            onSuccess = { guardado = true }
        )
        advanceUntilIdle()

        assertTrue("no debería haber error: $error", guardado)
        assertEquals(null, error)

        val guardadoEnDb = db.productoDao().getProductById(id)
        assertNotNull(guardadoEnDb)
        assertEquals("remote-abc", guardadoEnDb!!.remoteId)
        assertEquals("https://cloudinary/foto.jpg", guardadoEnDb.remotePhotoUrl)
        assertEquals(1234L, guardadoEnDb.createdAt)
        // El barcode se guarda canónico (sin espacios).
        assertEquals("111", guardadoEnDb.barcode)
        // Y el resto de los datos editados sí se actualizan.
        assertEquals("Leche editada", guardadoEnDb.name)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2) Si el precio no cambió, no se inserta un RegistroPrecio nuevo
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun si_el_precio_no_cambio_no_inserta_registro_de_precio() = runTest {
        val storeId = crearLocal()
        val id = db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche",
                weightQuantity = "1L",
                photoUri = "file:///local/leche.jpg"
            )
        )
        db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(
                productId = id,
                storeId = storeId,
                price = 25.0
            )
        )

        val viewModel = ProductViewModel(repository)
        var error: UiMessage? = null
        var guardado = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = id,
            barcode = "111",
            name = "Leche",
            weightQuantity = "1L",
            photoUri = "file:///local/leche.jpg",
            price = 25.0,
            onError = { error = it },
            onSuccess = { guardado = true }
        )
        advanceUntilIdle()

        assertTrue("no debería haber error: $error", guardado)
        val registros = db.registroPrecioDao()
            .getPriceHistoryForProductAtStore(id, storeId).first()
        assertEquals("el precio no cambió: no debe sumar un registro al historial", 1, registros.size)

        // Con otro precio sí se agrega: el assert anterior no es trivial.
        var guardadoConPrecioNuevo = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = id,
            barcode = "111",
            name = "Leche",
            weightQuantity = "1L",
            photoUri = "file:///local/leche.jpg",
            price = 30.0,
            onError = { error = it },
            onSuccess = { guardadoConPrecioNuevo = true }
        )
        advanceUntilIdle()

        assertTrue(guardadoConPrecioNuevo)
        val registros2 = db.registroPrecioDao()
            .getPriceHistoryForProductAtStore(id, storeId).first()
        assertEquals(2, registros2.size)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3) Colisión de barcode: se reporta el error y NO se guarda nada
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun colision_de_barcode_reporta_el_error_y_no_guarda_nada() = runTest {
        val storeId = crearLocal()
        // Otro producto YA tiene el barcode 111.
        db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche de otro lado",
                weightQuantity = "1L",
                photoUri = "file:///local/otro.jpg"
            )
        )
        // El producto que se está editando tiene otro barcode.
        val id = db.productoDao().insertProduct(
            Producto(
                barcode = "222",
                name = "Leche original",
                weightQuantity = "1L",
                photoUri = "file:///local/leche.jpg"
            )
        )

        val viewModel = ProductViewModel(repository)
        var error: UiMessage? = null
        var guardado = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = id,
            barcode = " 111 ", // con espacios: el chequeo compara contra el valor canónico
            name = "Leche editada",
            weightQuantity = "1L",
            photoUri = "file:///local/leche.jpg",
            price = 25.0,
            onError = { error = it },
            onSuccess = { guardado = true }
        )
        advanceUntilIdle()

        assertFalse("no se debe guardar cuando el barcode está en uso", guardado)
        assertNotNull("tiene que reportar el error", error)
        assertTrue("el error tiene que mencionar el barcode: $error", error!!.args.contains("111"))

        // No se guardó ni el producto (sigue con su nombre y su barcode) ni el precio.
        val sinCambios = db.productoDao().getProductById(id)
        assertEquals("Leche original", sinCambios?.name)
        assertEquals("222", sinCambios?.barcode)
        assertEquals(
            0,
            db.registroPrecioDao().getPriceHistoryForProduct(id).first().size
        )
        // Y el producto dueño del barcode tampoco se tocó.
        val dueno = db.productoDao().getProductByBarcode("111")
        assertEquals("Leche de otro lado", dueno?.name)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 4) Precio negativo: se reporta el error y NO se guarda nada
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun precio_negativo_reporta_el_error_y_no_guarda_nada() = runTest {
        val storeId = crearLocal()
        val id = db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche",
                weightQuantity = "1L",
                photoUri = "file:///local/leche.jpg"
            )
        )

        val viewModel = ProductViewModel(repository)
        var error: UiMessage? = null
        var guardado = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = id,
            barcode = "111",
            name = "Leche editada",
            weightQuantity = "1L",
            photoUri = "file:///local/leche.jpg",
            price = -5.0,
            onError = { error = it },
            onSuccess = { guardado = true }
        )
        advanceUntilIdle()

        assertFalse("no se debe guardar con precio negativo", guardado)
        assertNotNull("tiene que reportar el error", error)
        assertEquals(R.string.error_product_price_required, error!!.resId)

        // No se guardó ningún registro de precio.
        assertEquals(
            "un precio negativo no puede sumar una fila al historial",
            0,
            db.registroPrecioDao().getPriceHistoryForProduct(id).first().size
        )
        // Y el producto no cambió.
        val sinCambios = db.productoDao().getProductById(id)
        assertEquals("Leche", sinCambios?.name)
        assertEquals("111", sinCambios?.barcode)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 5) Coma decimal: el precio se guarda EXACTO, sin redondear
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun precio_con_coma_decimal_se_guarda_exacto_sin_redondear() = runTest {
        val storeId = crearLocal()
        val id = db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche",
                weightQuantity = "1L",
                photoUri = "file:///local/leche.jpg"
            )
        )

        // Es lo que sale de parsear "25,50" con coma decimal (teclado es-UY).
        val precio = parsePriceInput("25,50")!!
        assertEquals(25.5, precio, 0.0)

        val viewModel = ProductViewModel(repository)
        var error: UiMessage? = null
        var guardado = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = id,
            barcode = "111",
            name = "Leche",
            weightQuantity = "1L",
            photoUri = "file:///local/leche.jpg",
            price = precio,
            onError = { error = it },
            onSuccess = { guardado = true }
        )
        advanceUntilIdle()

        assertTrue("no debería haber error: $error", guardado)
        assertEquals(null, error)

        val registros = db.registroPrecioDao()
            .getPriceHistoryForProductAtStore(id, storeId).first()
        assertEquals("tiene que quedar un solo registro en el historial", 1, registros.size)

        val registro = registros.first()
        assertEquals(25.5, registro.price, 0.0)
        // Y no se redondeó ni a 25 ni a 26.
        assertTrue("el precio no se puede redondear a 25", registro.price != 25.0)
        assertTrue("el precio no se puede redondear a 26", registro.price != 26.0)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 6) Alta con barcode repetido: no se pisa nada hasta que el usuario confirme
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun alta_con_barcode_existente_no_guarda_nada_hasta_confirmar() = runTest {
        val storeId = crearLocal()
        val idExistente = db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche",
                weightQuantity = "1L",
                photoUri = "file:///local/leche.jpg"
            )
        )

        val viewModel = ProductViewModel(repository)
        var conflicto: Producto? = null
        var error: UiMessage? = null
        var guardado = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = 0L,
            barcode = " 111 ", // con espacios: el chequeo compara contra el valor canónico
            name = "Leche descremada",
            weightQuantity = "1L",
            photoUri = null,
            price = 30.0,
            onBarcodeConflict = { conflicto = it },
            onError = { error = it },
            onSuccess = { guardado = true }
        )
        advanceUntilIdle()

        assertFalse("sin confirmación no se puede guardar", guardado)
        assertNotNull("tiene que avisar el conflicto", conflicto)
        assertEquals("el conflicto es del producto dueño del barcode", idExistente, conflicto!!.id)
        assertEquals("el conflicto no es un error de guardado", null, error)

        // El producto ajeno quedó intacto y no se agregó ningún precio.
        val sinCambios = db.productoDao().getProductById(idExistente)
        assertEquals("Leche", sinCambios?.name)
        assertEquals(
            0,
            db.registroPrecioDao().getPriceHistoryForProduct(idExistente).first().size
        )
    }

    @Test
    fun alta_con_confirmacion_actualiza_el_producto_existente_y_agrega_el_precio() = runTest {
        val storeId = crearLocal()
        val idExistente = db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche",
                weightQuantity = "1L",
                photoUri = "file:///local/leche.jpg"
            )
        )

        val viewModel = ProductViewModel(repository)
        var conflicto: Producto? = null
        var guardado = false
        viewModel.saveProductWithPrice(
            storeId = storeId,
            productId = 0L,
            barcode = "111",
            name = "Leche descremada",
            weightQuantity = "1L",
            photoUri = "file:///local/leche.jpg",
            price = 30.0,
            mergeExistingBarcode = true,
            onBarcodeConflict = { conflicto = it },
            onSuccess = { guardado = true }
        )
        advanceUntilIdle()

        assertTrue("con la confirmación tiene que guardar", guardado)
        assertEquals("ya confirmado, no vuelve a avisar", null, conflicto)

        val actualizado = db.productoDao().getProductById(idExistente)
        assertEquals("Leche descremada", actualizado?.name)
        assertEquals(
            "no puede haber dos productos con el mismo barcode",
            1,
            db.productoDao().getAllProducts().first().size
        )
        val registros = db.registroPrecioDao()
            .getPriceHistoryForProductAtStore(idExistente, storeId).first()
        assertEquals(1, registros.size)
        assertEquals(30.0, registros.first().price, 0.0)
    }
}
