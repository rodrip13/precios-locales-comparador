package com.rodrip.precioslocales.comparador.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.data.local.AppDatabase
import com.rodrip.precioslocales.comparador.data.local.SyncWatermarkStore
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.remote.PushResult
import com.rodrip.precioslocales.comparador.data.remote.RemoteProductDto
import com.rodrip.precioslocales.comparador.data.remote.RemoteProductSource
import com.rodrip.precioslocales.comparador.data.remote.RemoteUnavailableException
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Tests del `SyncManager` con fakes (#13).
 *
 * Lo que se verifica acá es lo que no se puede ver en la app:
 *
 *  - Si el pull falla, la marca de sync NO se avanza: si se avanzara, los
 *    productos que no se pudieron traer nunca se volverían a pedir (la sync
 *    se saltaría ese rango para siempre).
 *  - Un barcode repetido no crea un producto duplicado.
 *
 * La base es Room en memoria (como en `ProductViewModelSaveTest`): los DAOs
 * son los de verdad, así que el índice único de barcode también está activo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SyncManagerTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            // Mismo índice parcial de barcode que tienen las bases reales.
            .addCallback(AppDatabase.CALLBACK)
            .setQueryExecutor(dispatcher.asExecutor())
            .setTransactionExecutor(dispatcher.asExecutor())
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun syncManager(
        remote: RemoteProductSource,
        preferences: SyncWatermarkStore
    ): SyncManager = SyncManager(
        context = ApplicationProvider.getApplicationContext(),
        productoDao = db.productoDao(),
        remoteDataSource = remote,
        syncPreferences = preferences,
        // La sesión de Firebase no se toca en el test.
        authProvider = { "uid-de-prueba" }
    )

    // ────────────────────────────────────────────────────────────────────────────
    // 1) Pull fallido: la marca de sync NO se avanza
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun si_el_pull_falla_no_avanza_la_marca_de_sync() = runTest {
        val remote = FakeRemoteSource().apply {
            pullFailure = RemoteUnavailableException("Sin conexión con Firestore: se cayó la red")
        }
        val preferences = FakeSyncPreferences(lastSyncedAt = 1_000L)

        val result = syncManager(remote, preferences).sync()

        // La marca sigue como estaba: no se guardó ninguna nueva.
        assertEquals(
            "un pull fallido no puede avanzar la marca de sync",
            emptyList<Long>(),
            preferences.saved
        )
        assertEquals(1_000L, preferences.lastSyncedAt)

        // Y el error se reporta (no se pierde en silencio).
        assertTrue("tiene que reportar el error: ${result.errors}", result.errors.isNotEmpty())
        assertTrue(
            "el error tiene que decir qué pasó: ${result.errors}",
            result.errors.any { it.contains("No se pudieron descargar") }
        )
        assertEquals(0, result.pulled)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2) Pull exitoso: la marca avanza hasta la fecha más alta del servidor
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun si_el_pull_va_bien_avanza_la_marca_hasta_la_fecha_del_servidor() = runTest {
        val remote = FakeRemoteSource().apply {
            pullResponse = listOf(
                RemoteProductDto(
                    remoteId = "remote-1",
                    barcode = "111",
                    name = "Leche",
                    weightQuantity = "1L",
                    updatedAt = 5_000L,
                    updatedAtFromServer = true
                ),
                RemoteProductDto(
                    remoteId = "remote-2",
                    barcode = "222",
                    name = "Pan",
                    weightQuantity = "1kg",
                    updatedAt = 9_000L,
                    updatedAtFromServer = true
                )
            )
        }
        val preferences = FakeSyncPreferences(lastSyncedAt = 1_000L)

        val result = syncManager(remote, preferences).sync()

        assertEquals(2, result.pulled)
        assertEquals(
            "la marca tiene que quedar en la fecha más alta que puso el servidor",
            listOf(9_000L),
            preferences.saved
        )
        assertTrue("no debería haber errores: ${result.errors}", result.errors.isEmpty())
        assertEquals("Leche", db.productoDao().getProductByBarcode("111")?.name)
    }

    @Test
    fun un_pull_vacio_no_avanza_la_marca() = runTest {
        val remote = FakeRemoteSource()
        val preferences = FakeSyncPreferences(lastSyncedAt = 1_000L)

        val result = syncManager(remote, preferences).sync()

        assertEquals(0, result.pulled)
        assertEquals(
            "sin documentos nuevos no hay fecha de servidor con la que avanzar",
            emptyList<Long>(),
            preferences.saved
        )
        assertEquals(1_000L, preferences.lastSyncedAt)
    }

    @Test
    fun los_documentos_viejos_con_fecha_de_cliente_no_avanzan_la_marca() = runTest {
        // Un documento escrito por una versión vieja de la app, con el reloj
        // del dispositivo desfasado hacia el futuro. Si la marca avanzara con
        // esa fecha, el pull siguiente dejaría de traer todo lo nuevo.
        val remote = FakeRemoteSource().apply {
            pullResponse = listOf(
                RemoteProductDto(
                    remoteId = "remote-viejo",
                    barcode = "333",
                    name = "Arroz",
                    weightQuantity = "1kg",
                    updatedAt = 9_999_999_999_999L,
                    updatedAtFromServer = false
                )
            )
        }
        val preferences = FakeSyncPreferences(lastSyncedAt = 1_000L)

        val result = syncManager(remote, preferences).sync()

        assertEquals("el documento igual se guarda", 1, result.pulled)
        assertEquals(
            "una fecha de cliente no puede mover la marca",
            emptyList<Long>(),
            preferences.saved
        )
        assertEquals(1_000L, preferences.lastSyncedAt)
        assertEquals("Arroz", db.productoDao().getProductByBarcode("333")?.name)
    }

    @Test
    fun la_marca_toma_la_fecha_del_servidor_aunque_haya_documentos_viejos() = runTest {
        val remote = FakeRemoteSource().apply {
            pullResponse = listOf(
                RemoteProductDto(
                    remoteId = "remote-viejo",
                    barcode = "444",
                    name = "Fideos",
                    weightQuantity = "500g",
                    updatedAt = 9_999_999_999_999L,
                    updatedAtFromServer = false
                ),
                RemoteProductDto(
                    remoteId = "remote-nuevo",
                    barcode = "555",
                    name = "Azúcar",
                    weightQuantity = "1kg",
                    updatedAt = 7_000L,
                    updatedAtFromServer = true
                )
            )
        }
        val preferences = FakeSyncPreferences(lastSyncedAt = 1_000L)

        syncManager(remote, preferences).sync()

        assertEquals(listOf(7_000L), preferences.saved)
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3) Barcode repetido: no se crea un duplicado
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun un_barcode_que_ya_existe_localmente_no_crea_un_duplicado() = runTest {
        db.productoDao().insertProduct(
            Producto(
                barcode = "111",
                name = "Leche local",
                weightQuantity = "1L",
                photoUri = "/fotos/leche.webp"
            )
        )
        val remote = FakeRemoteSource().apply {
            pullResponse = listOf(
                RemoteProductDto(
                    remoteId = "remote-1",
                    barcode = "111",
                    name = "Leche de la nube",
                    weightQuantity = "1L"
                )
            )
        }

        val result = syncManager(remote, FakeSyncPreferences()).sync()

        assertEquals("no tiene que traer productos nuevos", 0, result.pulled)
        val productos = db.productoDao().getAllProducts().first()
        assertEquals("no puede haber dos productos", 1, productos.size)
        assertEquals(1, productos.count { it.barcode == "111" })
    }

    @Test
    fun un_barcode_repetido_en_el_pull_no_crea_un_duplicado() = runTest {
        val remote = FakeRemoteSource().apply {
            pullResponse = listOf(
                RemoteProductDto(
                    remoteId = "remote-1",
                    barcode = "111",
                    name = "Leche",
                    weightQuantity = "1L"
                ),
                RemoteProductDto(
                    remoteId = "remote-2",
                    barcode = "111",
                    name = "Leche",
                    weightQuantity = "1L"
                )
            )
        }

        syncManager(remote, FakeSyncPreferences()).sync()

        val productos = db.productoDao().getAllProducts().first()
        assertEquals("no puede haber dos productos", 1, productos.size)
        assertEquals(1, productos.count { it.barcode == "111" })
    }

    // ────────────────────────────────────────────────────────────────────────────
    // Fakes
    // ────────────────────────────────────────────────────────────────────────────

    /**
     * Origen remoto falso: no toca Firebase ni Cloudinary.
     */
    private class FakeRemoteSource : RemoteProductSource {
        var pullResponse: List<RemoteProductDto> = emptyList()
        var pullFailure: Exception? = null
        var pushed = 0
        var uploadMissingPhotoCalls = 0

        override suspend fun pushProduct(product: Producto, uploaderUid: String): PushResult {
            pushed++
            return PushResult.AlreadyExists("remote-${product.id}", null)
        }

        override suspend fun uploadMissingPhoto(product: Producto): String? {
            uploadMissingPhotoCalls++
            return null
        }

        override suspend fun pullProductsSince(since: Long): List<RemoteProductDto> {
            pullFailure?.let { throw it }
            return pullResponse
        }
    }

    /**
     * Marca de sync falsa: guarda en memoria y anota cada guardado.
     */
    private class FakeSyncPreferences(var lastSyncedAt: Long = 0L) : SyncWatermarkStore {
        val saved = mutableListOf<Long>()

        override suspend fun getLastSyncedAtOnce(): Long = lastSyncedAt

        override suspend fun saveLastSyncedAt(timestamp: Long) {
            saved += timestamp
            lastSyncedAt = timestamp
        }
    }
}
