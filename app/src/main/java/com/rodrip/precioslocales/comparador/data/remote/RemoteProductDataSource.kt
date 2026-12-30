package com.rodrip.precioslocales.comparador.data.remote

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.ktx.firestore
import com.google.firebase.ktx.Firebase
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.util.ImageCompressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Date

/**
 * Resultado de subir un producto al catálogo compartido.
 */
sealed class PushResult {
    data class Uploaded(val remoteId: String, val remotePhotoUrl: String?) : PushResult()
    data class AlreadyExists(val remoteId: String, val remotePhotoUrl: String?) : PushResult()
    data class Error(val message: String) : PushResult()
}

/**
 * Lo que la sincronización necesita del origen remoto.
 *
 * Es una interface mínima a propósito: [RemoteProductDataSource] la implementa
 * y el `SyncManager` solo depende de esta, así se puede testear la sync con
 * un fake en vez de con Firebase.
 */
interface RemoteProductSource {
    /** Sube un producto al catálogo compartido. */
    suspend fun pushProduct(product: Producto, uploaderUid: String): PushResult

    /** Sube la foto de un producto que ya está en la nube pero sin foto. */
    suspend fun uploadMissingPhoto(product: Producto): String?

    /** Trae los productos publicados después de [since]. */
    suspend fun pullProductsSince(since: Long): List<RemoteProductDto>
}

/**
 * Acceso a datos remotos: Firestore para el catálogo, Cloudinary para las imágenes.
 * Principio First-Local: solo se consulta cuando es necesario.
 */
class RemoteProductDataSource(private val context: Context) : RemoteProductSource {

    companion object {
        private const val TAG = "RemoteProductDataSource"

        /**
         * Cantidad de documentos que trae cada página del pull. Paginar evita
         * una consulta gigante (y que se corte) cuando el catálogo tiene
         * muchos productos publicados desde la última sync.
         */
        const val PULL_PAGE_SIZE = 200L
    }

    private val db = Firebase.firestore
    private val collection = db.collection("products")

    /**
     * Las reglas de Firestore exigen sesión iniciada para leer y escribir
     * (`allow read: if request.auth != null`). La app usa auth anónima y la
     * sesión se pide al arrancar desde `MainApplication`, así que sin esto
     * una lectura temprana se llevaría un PERMISSION_DENIED.
     */
    private suspend fun ensureAuth() {
        AnonymousAuthManager.ensureSignedIn()
    }

    // ─── Búsqueda puntual por barcode (1 lectura Firestore) ───────────────────

    suspend fun fetchByBarcode(barcode: String): RemoteProductDto? {
        return try {
            ensureAuth()
            val snapshot = collection
                .whereEqualTo("barcode", barcode)
                .limit(1)
                .get()
                .await()
            snapshot.documents.firstOrNull()?.toDto()
        } catch (e: Exception) {
            // `null` significa "la consulta funcionó y no encontró nada".
            // Un fallo de red se distingue para que la UI no lo muestre como
            // "producto inexistente".
            if (RemoteUnavailableException.isConnectivityFailure(e)) {
                throw RemoteUnavailableException("Sin conexión con Firestore: ${e.message}", e)
            }
            throw e
        }
    }

    // ─── Búsqueda por nombre (prefijo, mín. 4 chars) ─────────────────────────

    /**
     * Busca productos en Firestore cuyo nombre empiece con [query].
     * Usa búsqueda de rango ASCII — requiere índice ASC en el campo "name".
     * Mínimo 4 caracteres para evitar lecturas masivas.
     */
    suspend fun fetchByName(query: String): List<RemoteProductDto> {
        if (query.length < 4) return emptyList()
        return try {
            ensureAuth()
            val end = query.dropLast(1) + (query.last() + 1)
            val snapshot = collection
                .whereGreaterThanOrEqualTo("name", query)
                .whereLessThan("name", end)
                .limit(8)
                .get()
                .await()
            snapshot.documents.mapNotNull { it.toDto() }
        } catch (e: Exception) {
            // `emptyList()` significa "la consulta funcionó y no encontró nada".
            if (RemoteUnavailableException.isConnectivityFailure(e)) {
                throw RemoteUnavailableException("Sin conexión con Firestore: ${e.message}", e)
            }
            throw e
        }
    }

    // ─── PUSH: sube producto nuevo con deduplicación ──────────────────────────

    override suspend fun pushProduct(product: Producto, uploaderUid: String): PushResult {
        if (product.barcode.isNullOrBlank()) return PushResult.Error("Sin código de barras")

        // Barcode canónico: el mismo código, con o sin espacios, tiene que
        // apuntar al mismo documento y guardarse igual. Si el id se derivara
        // del valor sin trim y el campo guardara el valor con espacios, el
        // dedup no encontraría nunca el documento y el push rebotaría para
        // siempre (el producto nunca entraría al catálogo compartido).
        val barcode = product.barcode.trim()

        // Requisito: obligatorio tener imagen local para subir a la nube
        if (product.photoUri == null) {
            return PushResult.Error("La imagen es obligatoria para compartir el producto")
        }

        return try {
            ensureAuth()

            // 1. Verificar duplicado en Firestore
            val existing = collection
                .whereEqualTo("barcode", barcode)
                .limit(1)
                .get()
                .await()

            if (!existing.isEmpty) {
                val doc = existing.documents.first()
                val dto = doc.toDto()

                // Si ya existe pero no tiene foto en la nube, y nosotros sí tenemos localmente,
                // aprovechamos para subirla.
                if (dto.photoUrl == null) {
                    when (val upload = uploadLocalPhoto(product)) {
                        is CloudinaryUploader.Result.Success -> {
                            doc.reference.update("photoUrl", upload.url).await()
                            return PushResult.Uploaded(doc.id, upload.url)
                        }
                        // La foto no se pudo subir: se deja el motivo registrado
                        // y se sigue como si el producto ya existiera (#11).
                        is CloudinaryUploader.Result.Failure ->
                            Log.e(TAG, "No se pudo subir la foto de ${product.name}: ${upload.message}")
                    }
                }

                return PushResult.AlreadyExists(dto.remoteId, dto.photoUrl)
            }

            // 2. Subir imagen a Cloudinary
            val remotePhotoUrl = when (val upload = uploadLocalPhoto(product)) {
                is CloudinaryUploader.Result.Success -> upload.url
                // El motivo (código de Cloudinary y descripción) llega desde el
                // uploader: la subida ya no aborta "en silencio" (#11).
                is CloudinaryUploader.Result.Failure ->
                    return PushResult.Error("Error al subir la imagen: ${upload.message}")
            }

            // 3. Escribir documento en Firestore con id determinístico: dos
            // empujes del mismo barcode apuntan al mismo documento, así un
            // reintento no deja duplicados.
            //
            // La fecha la pone el servidor: con el reloj del dispositivo, dos
            // celulares desfasados dejaban el catálogo ordenado mal y la marca
            // de sync podía saltarse productos para siempre.
            val data = hashMapOf(
                "barcode" to barcode,
                "name" to product.name,
                "weightQuantity" to product.weightQuantity,
                "photoUrl" to remotePhotoUrl,
                "updatedAt" to FieldValue.serverTimestamp(),
                "uploadedBy" to uploaderUid
            )
            val docRef = collection.document(documentIdForBarcode(barcode))
            docRef.set(data).await()
            PushResult.Uploaded(docRef.id, remotePhotoUrl)

        } catch (e: Exception) {
            e.printStackTrace()
            PushResult.Error(e.message ?: "Error desconocido")
        }
    }

    /**
     * Sube solo la foto de un producto que ya tiene remoteId pero le falta la remotePhotoUrl.
     */
    override suspend fun uploadMissingPhoto(product: Producto): String? {
        val remoteId = product.remoteId ?: return null
        val localUri = product.photoUri ?: return null

        return try {
            ensureAuth()

            // Si el producto ya tiene foto en la nube, se reutiliza. Las reglas
            // solo permiten completar una foto que falta (nunca pisar una que ya
            // existe) y así no se vuelve a subir la imagen a Cloudinary en cada
            // sincronización.
            val snapshot = collection.document(remoteId).get().await()
            val existingPhoto = snapshot.getString("photoUrl")
            if (existingPhoto != null) return existingPhoto

            when (val upload = uploadLocalPhoto(product)) {
                is CloudinaryUploader.Result.Success -> {
                    collection.document(remoteId).update("photoUrl", upload.url).await()
                    upload.url
                }
                // El motivo queda registrado: la foto faltante no se pierde en
                // silencio (#11).
                is CloudinaryUploader.Result.Failure -> {
                    Log.e(TAG, "No se pudo subir la foto de ${product.name}: ${upload.message}")
                    null
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * Comprime la foto local del producto y la sube a Cloudinary.
     *
     * Devuelve el resultado de la subida (con el motivo si falló): el archivo
     * temporal se borra siempre.
     */
    private suspend fun uploadLocalPhoto(product: Producto): CloudinaryUploader.Result =
        withContext(Dispatchers.IO) {
            val uriStr = product.photoUri
                ?: return@withContext CloudinaryUploader.Result.Failure(
                    message = "el producto no tiene foto local",
                    code = null,
                    transient = false,
                    attempts = 0
                )
            val compressed = ImageCompressor.compress(context, Uri.parse(uriStr))
                ?: return@withContext CloudinaryUploader.Result.Failure(
                    message = "no se pudo comprimir la imagen local",
                    code = null,
                    transient = false,
                    attempts = 0
                )
            try {
                // Carpeta canónica: el mismo producto no debe aparecer en dos
                // carpetas distintas por tener espacios en el barcode.
                val folderBarcode = product.barcode?.trim().orEmpty()
                CloudinaryUploader.upload(compressed, folder = "products/$folderBarcode")
            } finally {
                compressed.delete() // limpiar archivo temporal
            }
        }

    // ─── PULL: trae novedades desde la última sync ────────────────────────────

    override suspend fun pullProductsSince(since: Long): List<RemoteProductDto> {
        return try {
            ensureAuth()

            // El campo `updatedAt` tiene dos formas: un `Timestamp` del servidor
            // (lo que escribe esta versión) y el número que escribían las
            // versiones viejas con el reloj del dispositivo. Firestore solo
            // compara contra valores del mismo tipo, así que con una sola
            // consulta los documentos viejos dejarían de aparecer y un install
            // nuevo se perdería el catálogo existente. Se piden los dos y se
            // mergea por id.
            val pulled = LinkedHashMap<String, RemoteProductDto>()

            val conFechaDeServidor = fetchPages(
                collection
                    .whereGreaterThan("updatedAt", Timestamp(Date(since)))
                    .orderBy("updatedAt")
            )
            conFechaDeServidor.forEach { pulled[it.remoteId] = it }

            val conFechaDeCliente = fetchPages(
                collection
                    .whereGreaterThan("updatedAt", since)
                    .orderBy("updatedAt")
            )
            conFechaDeCliente.forEach { pulled.putIfAbsent(it.remoteId, it) }

            pulled.values.toList()
        } catch (e: Exception) {
            // El pull NUNCA devuelve una lista vacía por error: si no se puede
            // traer el catálogo, el error tiene que llegar a la UI. Si se
            // devuelve emptyList() la sync avanzaría la marca de tiempo y los
            // productos que faltan nunca se volverían a pedir.
            if (RemoteUnavailableException.isConnectivityFailure(e)) {
                throw RemoteUnavailableException("Sin conexión con Firestore: ${e.message}", e)
            }
            throw e
        }
    }

    /**
     * Recorre todas las páginas de una consulta del pull, de a
     * [PULL_PAGE_SIZE] documentos.
     */
    private suspend fun fetchPages(baseQuery: Query): List<RemoteProductDto> {
        val pulled = mutableListOf<RemoteProductDto>()
        var lastDocument: DocumentSnapshot? = null

        while (true) {
            var query = baseQuery.limit(PULL_PAGE_SIZE)

            val cursor = lastDocument
            if (cursor != null) {
                query = query.startAfter(cursor)
            }

            val snapshot = query.get().await()
            val documents = snapshot.documents
            if (documents.isEmpty()) break

            pulled += documents.mapNotNull { it.toDto() }

            // Última página: no hay nada más que traer.
            if (documents.size < PULL_PAGE_SIZE) break
            lastDocument = documents.last()
        }

        return pulled
    }

    /**
     * ID determinístico del documento de Firestore para un barcode.
     *
     * Con un id fijo, dos empujes del mismo barcode apuntan al mismo documento:
     * un reintento no crea duplicados. Para los barcodes "normales"
     * (alfanuméricos) el id queda legible; para los raros se usa el hash
     * SHA-256, que además evita colisiones.
     *
     * El barcode llega canónico (sin espacios) desde `pushProduct`; el trim
     * interno es solo una red de seguridad.
     */
    private fun documentIdForBarcode(barcode: String): String {
        val clean = barcode.trim()
        return if (clean.length in 1..100 && clean.all { it.isLetterOrDigit() }) {
            "bc_$clean"
        } else {
            "bch_" + sha256(clean)
        }
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    // ─── Helper ───────────────────────────────────────────────────────────────

    private fun com.google.firebase.firestore.DocumentSnapshot.toDto(): RemoteProductDto {
        // El campo puede ser un `Timestamp` (lo que escribe esta versión) o un
        // número (lo que escribían las versiones viejas). Se lee el valor crudo
        // porque `getTimestamp`/`getLong` hacen un cast y revientan si el tipo
        // no es el que esperan.
        val rawUpdatedAt = get("updatedAt")
        val serverTime = (rawUpdatedAt as? Timestamp)?.toDate()?.time
        val clientTime = (rawUpdatedAt as? Number)?.toLong()

        return RemoteProductDto(
            remoteId = id,
            barcode = getString("barcode") ?: "",
            name = getString("name") ?: "",
            weightQuantity = getString("weightQuantity") ?: "",
            photoUrl = getString("photoUrl"),
            updatedAt = serverTime ?: clientTime ?: 0L,
            uploadedBy = getString("uploadedBy") ?: "",
            updatedAtFromServer = serverTime != null
        )
    }
}
