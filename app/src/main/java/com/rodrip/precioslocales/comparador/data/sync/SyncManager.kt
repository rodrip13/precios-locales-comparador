package com.rodrip.precioslocales.comparador.data.sync

import android.content.Context
import android.util.Log
import com.rodrip.precioslocales.comparador.data.local.SyncWatermarkStore
import com.rodrip.precioslocales.comparador.data.local.dao.ProductoDao
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.remote.AnonymousAuthManager
import com.rodrip.precioslocales.comparador.data.remote.PushResult
import com.rodrip.precioslocales.comparador.data.remote.RemoteProductSource
import com.rodrip.precioslocales.comparador.data.util.ImageCompressor

/**
 * Orquestador del ciclo de sincronización manual.
 *
 * FASE 1   – PUSH productos nuevos.
 * FASE 1.5 – PUSH fotos de productos vinculados sin foto remota.
 * FASE 2   – PULL productos nuevos de la nube.
 * FASE 3   – REPARACIÓN de fotos locales faltantes.
 *
 * Los locales comerciales NUNCA se sincronizan: no salen del teléfono (issue #1).
 *
 * Las dependencias remotas (origen de datos y marca de sync) son interfaces y
 * la sesión se pide por un proveedor inyectable: así la sync se puede testear
 * con fakes, sin Firebase (issue #13).
 */
class SyncManager(
    private val context: Context,
    private val productoDao: ProductoDao,
    private val remoteDataSource: RemoteProductSource,
    private val syncPreferences: SyncWatermarkStore,
    private val authProvider: suspend () -> String = { AnonymousAuthManager.ensureSignedIn() }
) {
    private val TAG = "SyncManager"

    data class SyncResult(
        val pushed: Int = 0,
        val pulled: Int = 0,
        val localPhotosRepaired: Int = 0,
        val remotePhotosUploaded: Int = 0,
        val skippedDuplicates: Int = 0,
        val errors: List<String> = emptyList()
    )

    suspend fun sync(): SyncResult {
        Log.d(TAG, "Iniciando proceso de sincronización...")
        val uid = try {
            authProvider()
        } catch (e: Exception) {
            Log.e(TAG, "Error de autenticación: ${e.message}")
            return SyncResult(errors = listOf("Sin conexión o error de autenticación: ${e.message}"))
        }

        var pushed = 0
        var remotePhotosUploaded = 0
        var pulled = 0
        var localPhotosRepaired = 0
        var skipped = 0
        val errors = mutableListOf<String>()

        // ── FASE 1: PUSH productos ────────────────────────────────────────────
        val unsynced = productoDao.getUnsynced()
        Log.d(TAG, "Productos locales sin sincronizar: ${unsynced.size}")
        for (product in unsynced) {
            when (val result = remoteDataSource.pushProduct(product, uid)) {
                is PushResult.Uploaded -> {
                    productoDao.updateSyncInfo(product.id, result.remoteId, result.remotePhotoUrl)
                    pushed++
                }
                is PushResult.AlreadyExists -> {
                    productoDao.updateSyncInfo(product.id, result.remoteId, result.remotePhotoUrl)
                    skipped++
                }
                is PushResult.Error -> errors.add("${product.name}: ${result.message}")
            }
        }

        // ── FASE 1.5: PUSH fotos locales que faltan en la nube ────────────────
        val missingRemotePhotos = productoDao.getProductsMissingRemotePhoto()
        Log.d(TAG, "Productos con foto local pero sin foto en la nube: ${missingRemotePhotos.size}")
        for (product in missingRemotePhotos) {
            val remoteUrl = remoteDataSource.uploadMissingPhoto(product)
            if (remoteUrl != null) {
                productoDao.updateRemotePhotoUrl(product.id, remoteUrl)
                remotePhotosUploaded++
            }
        }

        // ── FASE 2: PULL productos ────────────────────────────────────────────
        // Margen de solapamiento: se pide un poco más atrás de la marca para no
        // perder un producto publicado justo en el borde. Los repetidos son
        // idempotentes.
        val since = syncPreferences.getLastSyncedAtOnce() - PULL_OVERLAP_MS
        Log.d(TAG, "Buscando novedades en la nube desde: $since")
        var pullOk = true
        val remoteProducts = try {
            remoteDataSource.pullProductsSince(since)
        } catch (e: Exception) {
            // Si el pull falla, la marca de sync NO se avanza: si se avanzara,
            // los productos que no se pudieron traer nunca se volverían a pedir
            // (la sync se saltaría ese rango para siempre).
            pullOk = false
            Log.e(TAG, "FASE 2 (PULL) falló: ${e.message}")
            errors.add("No se pudieron descargar los productos: ${e.message ?: "error desconocido"}")
            emptyList()
        }
        Log.d(TAG, "Productos encontrados en la nube: ${remoteProducts.size}")
        for (dto in remoteProducts) {
            val existing = dto.barcode.takeIf { it.isNotBlank() }
                ?.let { productoDao.getProductByBarcode(it) }
            if (existing == null) {
                val localPhotoUri = dto.photoUrl?.let { ImageCompressor.downloadAndSave(context, it) }
                productoDao.insertProduct(
                    Producto(
                        barcode = dto.barcode,
                        name = dto.name,
                        weightQuantity = dto.weightQuantity,
                        photoUri = localPhotoUri,
                        remoteId = dto.remoteId,
                        remotePhotoUrl = dto.photoUrl
                    )
                )
                pulled++
            } else {
                if (existing.remoteId == null || existing.remotePhotoUrl == null) {
                    productoDao.updateSyncInfo(existing.id, dto.remoteId, dto.photoUrl ?: existing.remotePhotoUrl)
                }
            }
        }

        // ── FASE 3: REPARACIÓN fotos locales faltantes ───────────────────────
        val missingLocalPhotos = productoDao.getProductsMissingLocalPhoto()
        Log.d(TAG, "Reparando productos sin foto local: ${missingLocalPhotos.size}")
        for (product in missingLocalPhotos) {
            val url = product.remotePhotoUrl ?: continue
            val localUri = ImageCompressor.downloadAndSave(context, url)
            if (localUri != null) {
                productoDao.updateProduct(product.copy(photoUri = localUri))
                localPhotosRepaired++
            }
        }

        if (pullOk) {
            // La marca sale del servidor: el `updatedAt` más alto de los
            // documentos traídos. Antes se guardaba `System.currentTimeMillis()`
            // del dispositivo, y un celular con el reloj adelantado dejaba la
            // marca por delante del catálogo: los productos que publicaban los
            // demás en ese hueco no entraban nunca.
            //
            // Si el pull no trae ningún documento con fecha de servidor, la
            // marca no se toca. Los documentos viejos (con el número que
            // escribía la app anterior) no pueden marcar: un reloj desfasado
            // hacia el futuro la envenenaría.
            val maxServerTime = remoteProducts
                .filter { it.updatedAtFromServer }
                .maxOfOrNull { it.updatedAt }

            if (maxServerTime != null) {
                syncPreferences.saveLastSyncedAt(maxServerTime)
            } else {
                Log.d(TAG, "No se avanza lastSyncedAt: el pull no trajo documentos con fecha de servidor")
            }
        } else {
            Log.w(TAG, "No se avanza lastSyncedAt porque el pull falló")
        }
        Log.d(TAG, "Sincronización terminada. Products pushed=$pushed pulled=$pulled")

        return SyncResult(
            pushed = pushed,
            pulled = pulled,
            localPhotosRepaired = localPhotosRepaired,
            remotePhotosUploaded = remotePhotosUploaded,
            skippedDuplicates = skipped,
            errors = errors
        )
    }

    companion object {
        /**
         * Margen de solapamiento del pull, en milisegundos (5 minutos).
         *
         * Cubre un producto publicado justo en el borde de la marca: se vuelve
         * a pedir un poco más atrás y los repetidos son idempotentes.
         *
         * Ya no hace falta para tolerar desfasaje de reloj: el `updatedAt` lo
         * pone el servidor y la marca sale del `updatedAt` más alto recibido,
         * no del reloj del dispositivo.
         */
        const val PULL_OVERLAP_MS = 5 * 60 * 1000L
    }
}
