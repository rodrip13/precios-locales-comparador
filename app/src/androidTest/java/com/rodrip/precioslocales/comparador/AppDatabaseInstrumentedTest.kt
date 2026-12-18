package com.rodrip.precioslocales.comparador

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rodrip.precioslocales.comparador.data.local.AppDatabase
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test instrumentado de la base real: abre la base de Room y comprueba que los
 * DAOs y las relaciones entre tablas funcionan sobre SQLite de verdad.
 *
 * Corre en un dispositivo o emulador (`connectedDebugAndroidTest`); no corre
 * en el CI, que usa los tests unitarios.
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseInstrumentedTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun guarda_y_consulta_un_registro_de_precio() = runBlocking {
        val storeId = db.localComercialDao().insertStore(
            LocalComercial(
                name = "Tienda Uno",
                address = "Av. Siempreviva 742",
                hours = "9-18",
                latitude = -34.6037,
                longitude = -58.3816,
                department = "Buenos Aires",
                localidad = "Palermo"
            )
        )
        val productId = db.productoDao().insertProduct(
            Producto(
                barcode = "7791234567890",
                name = "Leche",
                weightQuantity = "1 L",
                photoUri = null
            )
        )
        db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(productId = productId, storeId = storeId, price = 25.5)
        )

        val historial = db.registroPrecioDao()
            .getPriceHistoryForProduct(productId)
            .first()

        assertEquals(1, historial.size)
        assertEquals(25.5, historial.first().price, 0.0)
        assertTrue(historial.first().timestamp > 0L)
    }

    @Test
    fun borra_el_producto_y_arrastra_sus_registros_de_precio() = runBlocking {
        val storeId = db.localComercialDao().insertStore(
            LocalComercial(
                name = "Tienda Uno",
                address = "Av. Siempreviva 742",
                hours = "9-18",
                latitude = -34.6037,
                longitude = -58.3816,
                department = "Buenos Aires",
                localidad = "Palermo"
            )
        )
        val productId = db.productoDao().insertProduct(
            Producto(
                barcode = "7791234567890",
                name = "Leche",
                weightQuantity = "1 L",
                photoUri = null
            )
        )
        db.registroPrecioDao().insertPriceRecord(
            RegistroPrecio(productId = productId, storeId = storeId, price = 25.5)
        )

        val producto = db.productoDao().getProductById(productId)
        assertTrue(producto != null)
        db.productoDao().deleteProduct(producto!!)

        val historial = db.registroPrecioDao()
            .getPriceHistoryForProduct(productId)
            .first()

        assertTrue(
            "el ON DELETE CASCADE tiene que borrar los registros de precio",
            historial.isEmpty()
        )
    }
}
