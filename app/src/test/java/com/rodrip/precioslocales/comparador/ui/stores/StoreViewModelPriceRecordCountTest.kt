package com.rodrip.precioslocales.comparador.ui.stores

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.data.local.AppDatabase
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.repository.MainRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * El borrado de un local se lleva TODOS sus registros de precio por CASCADE
 * (`price_records.storeId -> stores.id`), así que la confirmación tiene que decir
 * cuántos REGISTROS se borran, no cuántos productos tienen precio (#7).
 *
 * El caso del enunciado: un local con 2 productos y 3 registros de precio → 3.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StoreViewModelPriceRecordCountTest {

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

    private suspend fun crearLocal(nombre: String): Long =
        db.localComercialDao().insertStore(
            LocalComercial(
                name = nombre,
                address = "Dir 123",
                hours = "9-21",
                latitude = -34.90,
                longitude = -56.16,
                department = "Montevideo",
                localidad = "Centro"
            )
        )

    private suspend fun crearProducto(barcode: String, name: String): Long =
        db.productoDao().insertProduct(
            Producto(
                barcode = barcode,
                name = name,
                weightQuantity = "1L",
                photoUri = null
            )
        )

    private suspend fun registrarPrecio(productId: Long, storeId: Long, precio: Double) {
        db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(productId = productId, storeId = storeId, price = precio)
        )
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 1) La consulta del DAO cuenta los REGISTROS de precio del local
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun el_dao_cuenta_los_registros_de_precio_del_local() = runTest {
        val storeId = crearLocal("Tienda")
        val leche = crearProducto("111", "Leche")
        val pan = crearProducto("222", "Pan")

        // 2 productos, 3 registros de precio en total.
        registrarPrecio(leche, storeId, 25.0)
        registrarPrecio(leche, storeId, 27.0)
        registrarPrecio(pan, storeId, 100.0)

        assertEquals(
            "son 3 registros de precio, no 2 productos",
            3,
            db.registroPrecioDao().countPriceRecordsForStore(storeId)
        )
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2) El ViewModel devuelve la misma cuenta
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun el_viewmodel_devuelve_la_cantidad_de_registros_de_precio() = runTest {
        val storeId = crearLocal("Tienda")
        val leche = crearProducto("111", "Leche")
        val pan = crearProducto("222", "Pan")

        registrarPrecio(leche, storeId, 25.0)
        registrarPrecio(leche, storeId, 27.0)
        registrarPrecio(pan, storeId, 100.0)

        val viewModel = StoreViewModel(repository)
        val conteo = viewModel.getPriceRecordCountForStore(storeId).first { it != null }

        assertEquals("el diálogo tiene que decir 3 registros", 3, conteo!!)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3) Un local sin precios cuenta 0 (no hay registros que borrar)
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun un_local_sin_precios_cuenta_cero() = runTest {
        val storeId = crearLocal("Tienda vacía")

        assertEquals(0, db.registroPrecioDao().countPriceRecordsForStore(storeId))

        val viewModel = StoreViewModel(repository)
        val conteo = viewModel.getPriceRecordCountForStore(storeId).first { it != null }
        assertEquals(0, conteo!!)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 4) La cuenta es POR local: los registros de otro local no se suman
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun la_cuenta_es_por_local() = runTest {
        val storeId = crearLocal("Tienda")
        val otroStoreId = crearLocal("Otra tienda")
        val leche = crearProducto("111", "Leche")

        registrarPrecio(leche, storeId, 25.0)
        registrarPrecio(leche, otroStoreId, 30.0)
        registrarPrecio(leche, otroStoreId, 31.0)

        assertEquals(1, db.registroPrecioDao().countPriceRecordsForStore(storeId))
        assertEquals(2, db.registroPrecioDao().countPriceRecordsForStore(otroStoreId))

        val viewModel = StoreViewModel(repository)
        val conteo = viewModel.getPriceRecordCountForStore(storeId).first { it != null }
        assertEquals("solo los registros de este local", 1, conteo!!)
    }
}
