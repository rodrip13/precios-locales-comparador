package com.rodrip.precioslocales.comparador.data.remote

import android.util.Log
import com.cloudinary.android.MediaManager
import com.cloudinary.android.callback.ErrorInfo
import com.cloudinary.android.callback.UploadCallback
import com.rodrip.precioslocales.comparador.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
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
 *
 * ## Reintentos (#11)
 *
 * Un fallo de red (se cayó el wifi, venció el timeout, Cloudinary devolvió un
 * 5xx o un 429) no es un fallo de la subida: la imagen se sube bien si se
 * insiste. Un fallo permanente (preset inválido, 401/403, formato o archivo
 * rechazado) no mejora reintentando.
 *
 * Por eso la subida reintenta SOLO los fallos transitorios, con backoff
 * exponencial, y nunca aborta "en silencio": si se agotan los intentos, el
 * llamador recibe el motivo del fallo (código y descripción), no un `null` sin
 * contexto.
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

    /** Intentos totales de una subida: el primero más los reintentos. */
    const val DEFAULT_MAX_ATTEMPTS: Int = 3

    /** Espera del primer reintento. Los siguientes la duplican (backoff exponencial). */
    const val BASE_RETRY_DELAY_MS: Long = 1_000L

    /** Tope de la espera entre reintentos. */
    const val MAX_RETRY_DELAY_MS: Long = 8_000L

    /**
     * Tiempo máximo de un intento antes de darlo por perdido.
     *
     * Sin este tope, una subida que se queda colgada (la red cae sin cerrar la
     * conexión) dejaría la corrutina esperando para siempre.
     */
    const val ATTEMPT_TIMEOUT_MS: Long = 60_000L

    /**
     * Resultado de UN intento de subida.
     *
     * Es la costura (seam) que permite testear la política de reintentos sin
     * Android: `MediaManager.get()` no se puede invocar en un test unitario.
     */
    sealed class Attempt {
        /** La imagen se subió y Cloudinary devolvió la URL segura. */
        data class Success(val url: String) : Attempt()

        /** La subida falló. Se conserva el código y la descripción del error. */
        data class Failure(val code: Int?, val description: String) : Attempt()
    }

    /**
     * Resultado de [upload]: la URL, o el motivo del fallo.
     *
     * Ya no se devuelve un `null` mudo: el llamador siempre sabe qué pasó.
     */
    sealed class Result {
        data class Success(val url: String, val attempts: Int) : Result()

        data class Failure(
            /** Motivo legible del fallo (incluye el código de Cloudinary). */
            val message: String,
            /** Código de error de Cloudinary, si lo hubo. */
            val code: Int?,
            /** `true` si el fallo era reintentable (se agotaron los intentos). */
            val transient: Boolean,
            /** Cuántos intentos se hicieron. */
            val attempts: Int
        ) : Result()
    }

    /**
     * Sube [file] a Cloudinary y devuelve el resultado de la subida.
     *
     * Reintenta los fallos transitorios (red caída, timeout, 5xx, 429) con
     * backoff exponencial. Los fallos permanentes (preset inválido, 401/403,
     * archivo o formato rechazado) no se reintentan: se devuelven enseguida
     * con su motivo.
     *
     * @param folder carpeta de destino. Si el upload preset define una, manda
     *   el preset.
     * @param maxAttempts intentos totales (1 = sin reintentos).
     * @param attemptTimeoutMs tiempo máximo de cada intento.
     * @param delayBeforeRetry espera entre reintentos. Es inyectable para que
     *   los tests no tarden segundos.
     * @param uploader hace UN intento. Es inyectable para poder simular
     *   fallos sin tocar la red.
     */
    suspend fun upload(
        file: File,
        folder: String = PRODUCTS_FOLDER,
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        attemptTimeoutMs: Long = ATTEMPT_TIMEOUT_MS,
        delayBeforeRetry: suspend (Long) -> Unit = { delay(it) },
        uploader: suspend (File, String) -> Attempt = ::uploadOnce
    ): Result {
        val rejection = validate(file)
        if (rejection != null) {
            Log.w(TAG, "Upload rechazado: $rejection")
            return Result.Failure(
                message = rejection,
                code = null,
                transient = false,
                attempts = 0
            )
        }

        val allowedAttempts = maxAttempts.coerceAtLeast(1)
        var attempts = 0
        var lastFailure: Attempt.Failure? = null

        while (attempts < allowedAttempts) {
            attempts++
            when (val outcome = runAttempt(uploader, file, folder, attemptTimeoutMs)) {
                is Attempt.Success -> {
                    Log.d(TAG, "Imagen subida a Cloudinary en $attempts intento(s)")
                    return Result.Success(outcome.url, attempts)
                }

                is Attempt.Failure -> {
                    lastFailure = outcome
                    val transient = isTransientFailure(outcome.code, outcome.description)
                    if (!transient) {
                        // Reintentar un preset inválido o un archivo rechazado
                        // solo gasta batería: se devuelve el motivo ya mismo.
                        Log.e(TAG, "Cloudinary rechazó la imagen (código ${outcome.code}): ${outcome.description}")
                        return Result.Failure(
                            message = describeFailure(outcome),
                            code = outcome.code,
                            transient = false,
                            attempts = attempts
                        )
                    }
                    if (attempts < allowedAttempts) {
                        val wait = backoffDelayMs(attempts)
                        Log.w(
                            TAG,
                            "Fallo transitorio de Cloudinary (código ${outcome.code}): ${outcome.description}. " +
                                    "Reintento en $wait ms"
                        )
                        delayBeforeRetry(wait)
                    }
                }
            }
        }

        val failure = lastFailure ?: Attempt.Failure(null, "error desconocido")
        Log.e(
            TAG,
            "Se agotaron los $allowedAttempts intentos de subir la imagen a Cloudinary: ${failure.description}"
        )
        return Result.Failure(
            message = describeFailure(failure),
            code = failure.code,
            transient = true,
            attempts = attempts
        )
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

    /**
     * `true` si el fallo se puede reintentar.
     *
     * La decisión se toma en este orden:
     *
     *  1. Si el error trae un código HTTP (el SDK lo deja en la descripción),
     *     manda el HTTP: 408 (timeout), 429 (límite de tasa) y 5xx (servidor
     *     caído) son transitorios; el resto de 4xx (400 formato o preset
     *     inválido, 401/403 sin permisos) son permanentes.
     *  2. Si no hay código HTTP pero la descripción delata un problema de
     *     red o de servidor (timeout, "internal server error", ...), es
     *     transitorio.
     *  3. Si no hay ninguna de las dos cosas, se usa el código local del SDK:
     *     los de red (NETWORK_ERROR, TOO_MANY_ERRORS, REQUEST_CANCELLED) son
     *     transitorios; el resto (archivo inexistente, payload vacío, firma
     *     inválida, opciones, preprocesado) son permanentes. Un fallo sin
     *     código (excepción inesperada) se reintenta: si en realidad era
     *     permanente, el reintento falla igual y se devuelve el motivo.
     */
    fun isTransientFailure(code: Int?, description: String): Boolean {
        val httpStatus = extractHttpStatus(description)
        if (httpStatus != null) {
            return httpStatus == HTTP_TIMEOUT || httpStatus == HTTP_TOO_MANY_REQUESTS || httpStatus >= 500
        }

        if (TRANSIENT_DESCRIPTION_MARKERS.any { description.contains(it, ignoreCase = true) }) {
            return true
        }

        return when (code) {
            // Fallo sin código: no se sabe bien qué pasó (excepción inesperada
            // o respuesta incompleta). Se reintenta: si el error era
            // permanente, el reintento falla igual y se devuelve el motivo.
            null -> true

            ErrorInfo.NETWORK_ERROR,
            ErrorInfo.TOO_MANY_ERRORS,
            ErrorInfo.REQUEST_CANCELLED -> true

            else -> false
        }
    }

    /**
     * Espera antes del reintento número [attempt] (1 = el primero).
     *
     * Backoff exponencial: 1s, 2s, 4s... hasta [MAX_RETRY_DELAY_MS].
     */
    fun backoffDelayMs(attempt: Int): Long {
        if (attempt < 1) return 0L
        val exponent = attempt - 1
        // El shift se hace en Long para no desbordar con muchos intentos.
        val factor = 1L shl exponent.coerceAtMost(30)
        return (BASE_RETRY_DELAY_MS * factor).coerceAtMost(MAX_RETRY_DELAY_MS)
    }

    /**
     * Ejecuta UN intento con tope de tiempo.
     *
     * Una excepción (por ejemplo, una de red que el SDK no llegó a
     * clasificar) se convierte en un fallo más: así una subida nunca revienta
     * la corrutina del llamador.
     */
    private suspend fun runAttempt(
        uploader: suspend (File, String) -> Attempt,
        file: File,
        folder: String,
        attemptTimeoutMs: Long
    ): Attempt = try {
        withTimeout(attemptTimeoutMs) { uploader(file, folder) }
    } catch (e: TimeoutCancellationException) {
        Attempt.Failure(null, "la subida no respondió en $attemptTimeoutMs ms")
    } catch (e: CancellationException) {
        // Cancelación de la corrutina que nos llama: no se la come el reintento.
        throw e
    } catch (e: Exception) {
        Attempt.Failure(null, e.message ?: e::class.java.simpleName)
    }

    private fun describeFailure(failure: Attempt.Failure): String =
        if (failure.code != null) {
            "Cloudinary (código ${failure.code}): ${failure.description}"
        } else {
            "Cloudinary: ${failure.description}"
        }

    /**
     * Sube el archivo a Cloudinary y espera el resultado.
     *
     * Acá está el `MediaManager` de verdad: es la única parte que necesita
     * Android, y por eso está detrás de la costura [Attempt].
     */
    private suspend fun uploadOnce(file: File, folder: String): Attempt =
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
                            if (!continuation.isActive) return
                            if (url.isNullOrBlank()) {
                                continuation.resume(
                                    Attempt.Failure(null, "Cloudinary respondió sin 'secure_url'")
                                )
                            } else {
                                continuation.resume(Attempt.Success(url))
                            }
                        }

                        override fun onError(requestId: String, error: ErrorInfo) {
                            Log.e(TAG, "Error de Cloudinary: ${error.description}")
                            if (continuation.isActive) {
                                continuation.resume(Attempt.Failure(error.code, error.description))
                            }
                        }

                        override fun onReschedule(requestId: String, error: ErrorInfo) {
                            // El SDK va a reintentar por su cuenta: NO se corta la
                            // subida acá. Si el reintento termina bien llega
                            // onSuccess; si termina mal, llega onError.
                            Log.w(TAG, "Cloudinary reintenta: ${error.description}")
                        }
                    })
                    .dispatch()
            } catch (e: Exception) {
                Log.e(TAG, "No se pudo subir la imagen: ${e.message}")
                if (continuation.isActive) {
                    continuation.resume(Attempt.Failure(null, e.message ?: "error desconocido"))
                }
            }
        }

    /** HTTP 408: el servidor cortó la espera. */
    private const val HTTP_TIMEOUT = 408

    /** HTTP 429: se pasó el límite de tasa. */
    private const val HTTP_TOO_MANY_REQUESTS = 429

    /**
     * Formas en las que el SDK deja el código HTTP del servidor.
     *
     * Para un status inesperado (401, 403, 429, 5xx...) el SDK lanza
     * "Server returned unexpected status code - 429 - {...}"; para los
     * que devuelve el JSON de error (400, 404, 500) el `http_code` puede
     * venir dentro del cuerpo.
     */
    private val HTTP_STATUS_REGEXES = listOf(
        Regex("status code\\s*-\\s*(\\d{3})", RegexOption.IGNORE_CASE),
        Regex("\"http_code\"\\s*:\\s*(\\d{3})", RegexOption.IGNORE_CASE)
    )

    /**
     * Palabras que delatan un fallo transitorio cuando el error no trae
     * código HTTP (por ejemplo, el "Internal server error" de Cloudinary).
     */
    private val TRANSIENT_DESCRIPTION_MARKERS = listOf(
        "timeout",
        "timed out",
        "time out",
        "internal server error",
        "server error",
        "service unavailable",
        "temporarily unavailable",
        "try again",
        "rate limit",
        "too many requests",
        "connection reset",
        "connection refused",
        "unable to resolve host",
        "network is unreachable",
        "unexpected end of stream"
    )

    /** Saca el código HTTP de la descripción del error, si está. */
    private fun extractHttpStatus(description: String): Int? {
        for (regex in HTTP_STATUS_REGEXES) {
            val match = regex.find(description) ?: continue
            val status = match.groupValues[1].toIntOrNull()
            if (status != null) return status
        }
        return null
    }
}
