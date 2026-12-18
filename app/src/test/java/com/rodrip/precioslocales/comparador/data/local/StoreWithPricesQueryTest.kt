package com.rodrip.precioslocales.comparador.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.local.model.PriceFreshness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asExecutor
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
 * Tests de `RegistroPrecioDao.getStoresWithPricesForProduct` (#13).
 *
 * La query devuelve el ÚLTIMO precio de cada local para un producto, con desempate
 * determinista (`ORDER BY pr2.timestamp DESC, pr2.id DESC LIMIT 1`) y orden `price ASC`.
 *
 * La query NO filtra por vigencia: eso lo hace después `getCheapestPriceForProduct`, que
 * usa `PriceFreshness.freshSince()` (30 días). Estos tests cubren las dos caras:
 * un precio viejo se sigue mostrando (marcado como desactualizado) pero no gana como
 * "más barato".
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StoreWithPricesQueryTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(dispatcher.asExecutor())
            .setTransactionExecutor(dispatcher.asExecutor())
            .build()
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

    private suspend fun crearProducto(barcode: String, nombre: String): Long =
        db.productoDao().insertProduct(
            Producto(
                barcode = barcode,
                name = nombre,
                weightQuantity = "1L",
                photoUri = null
            )
        )

    // ────────────────────────────────────────────────────────────────────────────
    // 1) Empate de timestamp: una sola fila por local, gana el id más alto
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun empate_de_timestamp_devuelve_una_sola_fila_del_local_con_el_id_mas_alto() = runTest {
        val storeId = crearLocal("Tienda Empate")
        val productId = crearProducto("7790000000001", "Leche")

        // Los dos registros caen en el MISMO milisegundo: el desempate lo define el id.
        val timestamp = 1_700_000_000_000L
        val idBajo = db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(
                productId = productId,
                storeId = storeId,
                price = 10.0,
                timestamp = timestamp
            )
        )
        val idAlto = db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(
                productId = productId,
                storeId = storeId,
                price = 20.0,
                timestamp = timestamp
            )
        )
        assertTrue("el segundo registro tiene que tener un id mayor", idAlto > idBajo)
        advanceUntilIdle()

        val filas = db.registroPrecioDao().getStoresWithPricesForProduct(productId).first()

        // Exactamente una fila para ese local (nada de duplicados por el empate).
        assertEquals("tiene que haber una sola fila por local", 1, filas.size)
        assertEquals("no puede haber dos filas del mismo local", 1, filas.map { it.store.id }.distinct().size)
        assertEquals(storeId, filas.first().store.id)

        // Y es la del id más alto: el registro con idAlto (precio 20.0).
        assertEquals("el desempate tiene que ser por id", 20.0, filas.first().price, 0.0)
        assertEquals(timestamp, filas.first().lastUpdate)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2) Precio viejo: aparece igual, pero no es el más barato vigente
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun precio_viejo_aparece_desactualizado_pero_no_gana_como_mas_barato_vigente() = runTest {
        val storeVigente = crearLocal("Tienda Vigente")
        val storeViejo = crearLocal("Tienda Vieja")
        val productId = crearProducto("7790000000002", "Yogur")

        val ahora = System.currentTimeMillis()
        // Más viejo que MAX_AGE_DAYS: 10 días de margen para que no dependa del reloj.
        val timestampViejo = ahora - (PriceFreshness.MAX_AGE_DAYS + 10L) * DIA_EN_MS

        db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(
                productId = productId,
                storeId = storeVigente,
                price = 30.0,
                timestamp = ahora
            )
        )
        db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(
                productId = productId,
                storeId = storeViejo,
                price = 10.0,
                timestamp = timestampViejo
            )
        )
        advanceUntilIdle()

        val filas = db.registroPrecioDao().getStoresWithPricesForProduct(productId).first()

        // Los dos locales aparecen: la query no filtra por vigencia.
        assertEquals("los dos locales tienen que aparecer", 2, filas.size)

        // Orden: price ASC → primero el más barato (el viejo), después el vigente.
        assertEquals(storeViejo, filas[0].store.id)
        assertEquals(storeVigente, filas[1].store.id)
        assertEquals(10.0, filas[0].price, 0.0)
        assertEquals(30.0, filas[1].price, 0.0)

        // El viejo está desactualizado; el vigente no.
        assertTrue("el precio viejo tiene que estar desactualizado", filas[0].isStale)
        assertFalse("el precio vigente no puede estar desactualizado", filas[1].isStale)
        assertTrue(
            "el precio viejo tiene que ser más viejo que MAX_AGE_DAYS",
            PriceFreshness.ageInDays(filas[0].lastUpdate) > PriceFreshness.MAX_AGE_DAYS
        )

        // El más barato VIGENTE ignora el precio viejo aunque sea el más barato.
        val masBarato = db.registroPrecioDao().getCheapestPriceForProduct(productId)
        assertNotNull("tiene que haber un precio vigente", masBarato)
        assertEquals("el precio viejo no puede ganar como más barato", storeVigente, masBarato!!.storeId)
        assertEquals(30.0, masBarato.price, 0.0)
    }

    private companion object {
        const val DIA_EN_MS = 24L * 60 * 60 * 1000
    }
}
