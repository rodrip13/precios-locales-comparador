package com.rodrip.precioslocales.comparador.data.remote

import android.util.Log
import com.cloudinary.android.MediaManager
import com.cloudinary.android.callback.ErrorInfo
import com.cloudinary.android.callback.UploadCallback
import com.rodrip.precioslocales.comparador.BuildConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/**
 * Sube imágenes a Cloudinary de forma no firmada (unsigned).
 *
 * ## Por qué esto es un vector de abuso
 *
 * La subida es *unsigned*: el nombre del preset va embebido en el APK, así que
 * cualquiera que tenga la app puede subir archivos a la cuenta de Cloudinary.
 * Y como las reglas de Firestore dejan que cualquiera complete el `photoUrl` de
 * un producto que todavía no tiene foto, el preset es la única barrera real
 * entre un usuario y la cuenta.
 *
 * ## Qué se puede hacer desde el cliente
 *
 *  - Rechazar archivos que no sean imágenes de un formato permitido.
 *  - Rechazar archivos por encima de un tamaño máximo. Esto tiene que hacerse
 *    del lado del cliente: Cloudinary no permite limitar el tamaño en el
 *    upload preset.
 *  - Mandar la carpeta de destino, para que las subidas de la app queden
 *    acotadas. `folder` es uno de los pocos parámetros que Cloudinary acepta
 *    en una subida unsigned; si el preset define una carpeta, manda el preset,
 *    y si no, se usa la que mande la app.
 *
 * ## Qué NO se puede hacer desde el cliente
 *
 * En una subida *unsigned*, Cloudinary ignora en silencio todo parámetro que
 * no esté en su lista de parámetros permitidos. Eso incluye `allowed_formats`,
 * `max_file_size` y las transformaciones de entrada: mandarlos desde la app
 * no hace nada. Esas restricciones van en el Upload Preset.
 *
 * La configuración exacta del preset está en `docs/cloudinary-preset.md`.
 */
object CloudinaryUploader {

    private const val TAG = "CloudinaryUploader"

    /**
     * Formatos de imagen que la app acepta subir.
     *
     * `webp` tiene que estar: es el formato que produce `ImageCompressor`, que
     * es el que genera el archivo que se sube. El `allowed_formats` del
     * preset tiene que incluir los mismos formatos o las subidas empiezan a
     * fallar.
     */
    val ALLOWED_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "png", "webp")

    /**
     * Tamaño máximo por archivo (10 MB).
     *
     * Las fotos que sube la app vienen comprimidas (400 px de lado máximo),
     * así que quedan muy por debajo. El límite está para que una subida
     * grande no termine llenando la cuenta.
     */
    const val MAX_FILE_SIZE_BYTES: Long = 10L * 1024 * 1024

    /** Carpeta raíz de las fotos de producto. */
    const val PRODUCTS_FOLDER: String = "products"

    /**
     * Sube [file] a Cloudinary y devuelve la URL segura, o `null` si no se pudo
     * subir (archivo rechazado o error de Cloudinary).
     *
     * @param folder carpeta de destino. Si el upload preset define una, manda
     *   el preset.
     */
    suspend fun upload(file: File, folder: String = PRODUCTS_FOLDER): String? {
        val rejection = validate(file)
        if (rejection != null) {
            Log.w(TAG, "Upload rechazado: $rejection")
            return null
        }
        return uploadToCloudinary(file, folder)
    }

    /**
     * Motivo por el que [file] no se puede subir, o `null` si es válido.
     *
     * Es una función pura (no toca red ni logging) para poder testearla sin
     * Android.
     */
    fun validate(file: File): String? {
        if (!file.exists()) return "el archivo no existe"
        if (!file.isFile) return "no es un archivo"

        val extension = file.extension.lowercase()
        if (extension !in ALLOWED_EXTENSIONS) {
            return "formato '$extension' no permitido (solo ${ALLOWED_EXTENSIONS.joinToString()})"
        }

        val size = file.length()
        if (size > MAX_FILE_SIZE_BYTES) {
            val limitMb = MAX_FILE_SIZE_BYTES / (1024 * 1024)
            return "el archivo pesa ${size / (1024 * 1024)} MB y el máximo es $limitMb MB"
        }

        return null
    }

    private suspend fun uploadToCloudinary(file: File, folder: String): String? =
        suspendCancellableCoroutine { continuation ->
            try {
                MediaManager.get().upload(file.absolutePath)
                    .unsigned(BuildConfig.CLOUDINARY_UPLOAD_PRESET)
                    .option("cloud_name", BuildConfig.CLOUDINARY_CLOUD_NAME)
                    .option("folder", folder)
                    .callback(object : UploadCallback {
                        override fun onStart(requestId: String) {}

                        override fun onProgress(
                            requestId: String,
                            bytes: Long,
                            totalBytes: Long
                        ) {}

                        override fun onSuccess(requestId: String, resultData: Map<*, *>) {
                            val url = resultData["secure_url"] as? String
                            if (continuation.isActive) continuation.resume(url)
                        }

                        override fun onError(requestId: String, error: ErrorInfo) {
                            Log.e(TAG, "Error de Cloudinary: ${error.description}")
                            if (continuation.isActive) continuation.resume(null)
                        }

                        override fun onReschedule(requestId: String, error: ErrorInfo) {
                            Log.w(TAG, "Cloudinary reintenta: ${error.description}")
                            if (continuation.isActive) continuation.resume(null)
                        }
                    })
                    .dispatch()
            } catch (e: Exception) {
                Log.e(TAG, "No se pudo subir la imagen: ${e.message}")
                if (continuation.isActive) continuation.resume(null)
            }
        }
}
