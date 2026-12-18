package com.rodrip.precioslocales.comparador.ui.products

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.data.local.AppDatabase
import com.rodrip.precioslocales.comparador.data.local.dao.RegistroPrecioDao
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.local.model.CsvExportRow
import com.rodrip.precioslocales.comparador.data.local.model.StoreWithPrice
import com.rodrip.precioslocales.comparador.data.repository.MainRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * El ViewModel tiene que devolver SIEMPRE el mismo StateFlow para el mismo id (#9).
 *
 * Antes cada llamada creaba un StateFlow nuevo: si el composable se olvidaba del
 * `remember`, la recomposición reiniciaba la suscripción a Room y la pantalla
 * volvía a su estado "cargando" (el flash de estado vacío). Con el cache, el
 * mismo id devuelve la misma instancia y pedirlo de nuevo NO abre una segunda
 * suscripción a Room.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ProductViewModelFlowCacheTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var dao: CountingPriceDao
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
        dao = CountingPriceDao(db.registroPrecioDao())
        repository = MainRepository(
            context = context,
            storeDao = db.localComercialDao(),
            productDao = db.productoDao(),
            priceDao = dao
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

    private suspend fun crearProducto(barcode: String, name: String): Long =
        db.productoDao().insertProduct(
            Producto(
                barcode = barcode,
                name = name,
                weightQuantity = "1L",
                photoUri = null
            )
        )

    // ────────────────────────────────────────────────────────────────────────────
    // 1) El mismo id devuelve SIEMPRE la misma instancia
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun el_mismo_id_devuelve_la_misma_instancia() {
        val viewModel = ProductViewModel(repository)

        assertSame(
            "el historial del mismo producto/local tiene que ser el mismo flow",
            viewModel.getPriceHistory(1L, 2L),
            viewModel.getPriceHistory(1L, 2L)
        )
        assertSame(
            "los productos con precio del mismo local tienen que ser el mismo flow",
            viewModel.getProductsWithPricesByStore(1L),
            viewModel.getProductsWithPricesByStore(1L)
        )
        assertSame(
            "los locales con precio del mismo producto tienen que ser el mismo flow",
            viewModel.getStoresWithPricesForProduct(1L),
            viewModel.getStoresWithPricesForProduct(1L)
        )
        assertSame(
            "el producto del mismo id tiene que ser el mismo flow",
            viewModel.getProductByIdFlow(1L),
            viewModel.getProductByIdFlow(1L)
        )
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2) Ids distintos devuelven instancias distintas
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun ids_distintos_devuelven_instancias_distintas() {
        val viewModel = ProductViewModel(repository)

        assertNotSame(
            "productos distintos → flows distintos",
            viewModel.getPriceHistory(1L, 2L),
            viewModel.getPriceHistory(3L, 2L)
        )
        assertNotSame(
            "locales distintos → flows distintos",
            viewModel.getPriceHistory(1L, 2L),
            viewModel.getPriceHistory(1L, 4L)
        )
        assertNotSame(
            "locales distintos → flows distintos",
            viewModel.getProductsWithPricesByStore(1L),
            viewModel.getProductsWithPricesByStore(2L)
        )
        assertNotSame(
            "productos distintos → flows distintos",
            viewModel.getStoresWithPricesForProduct(1L),
            viewModel.getStoresWithPricesForProduct(2L)
        )
        assertNotSame(
            "productos distintos → flows distintos",
            viewModel.getProductByIdFlow(1L),
            viewModel.getProductByIdFlow(2L)
        )
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3) Pedir de nuevo el mismo id NO crea una suscripción nueva a Room
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun pedir_de_nuevo_el_mismo_id_no_crea_una_suscripcion_nueva_a_room() = runTest {
        val storeId = crearLocal()
        val productId = crearProducto("111", "Leche")
        db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(productId = productId, storeId = storeId, price = 25.0)
        )

        val viewModel = ProductViewModel(repository)
        val flow = viewModel.getPriceHistory(productId, storeId)

        val job = launch { flow.collect { } }
        advanceUntilIdle()
        assertEquals("la primera suscripción a Room tiene que contar 1", 1, dao.priceHistorySubscriptions)

        // Esto es lo que pasa al recomponer: se pide el mismo id otra vez.
        val otraVez = viewModel.getPriceHistory(productId, storeId)
        assertSame("tiene que ser la MISMA instancia", flow, otraVez)

        val job2 = launch { otraVez.collect { } }
        advanceUntilIdle()
        assertEquals(
            "no se puede abrir una segunda suscripción a Room",
            1,
            dao.priceHistorySubscriptions
        )

        job.cancel()
        job2.cancel()
    }
}

/**
 * Envuelve el DAO real y cuenta cuántas veces se recolecta cada flow.
 *
 * Cada suscripción al flow de Room es una consulta real: si el ViewModel creara
 * un StateFlow nuevo por llamada, el contador subiría.
 */
private class CountingPriceDao(private val delegate: RegistroPrecioDao) : RegistroPrecioDao {

    var priceHistorySubscriptions = 0
        private set

    var storesWithPricesSubscriptions = 0
        private set

    override fun getPriceHistoryForProduct(productId: Long): Flow<List<RegistroPrecio>> =
        flow {
            priceHistorySubscriptions++
            emitAll(delegate.getPriceHistoryForProduct(productId))
        }

    override fun getPriceHistoryForProductAtStore(
        productId: Long,
        storeId: Long
    ): Flow<List<RegistroPrecio>> = flow {
        priceHistorySubscriptions++
        emitAll(delegate.getPriceHistoryForProductAtStore(productId, storeId))
    }

    override fun getStoresWithPricesForProduct(productId: Long): Flow<List<StoreWithPrice>> =
        flow {
            storesWithPricesSubscriptions++
            emitAll(delegate.getStoresWithPricesForProduct(productId))
        }

    override suspend fun getCheapestCurrentPriceForProduct(
        productId: Long,
        minTimestamp: Long
    ): RegistroPrecio? = delegate.getCheapestCurrentPriceForProduct(productId, minTimestamp)

    override suspend fun getAllRecordsForExport(): List<CsvExportRow> =
        delegate.getAllRecordsForExport()

    override suspend fun countPriceRecordsForStore(storeId: Long): Int =
        delegate.countPriceRecordsForStore(storeId)

    override suspend fun insertPriceRecord(record: RegistroPrecio): Long =
        delegate.insertPriceRecord(record)

    override suspend fun updatePriceRecord(record: RegistroPrecio) =
        delegate.updatePriceRecord(record)

    override suspend fun deletePriceRecord(record: RegistroPrecio) =
        delegate.deletePriceRecord(record)
}
