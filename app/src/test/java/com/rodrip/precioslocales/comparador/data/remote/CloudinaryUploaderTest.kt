package com.rodrip.precioslocales.comparador.data.remote

import com.cloudinary.android.callback.ErrorInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile

/**
 * Tests de la política de subida de imágenes.
 *
 * La subida a Cloudinary es *unsigned*: cualquiera con la app puede subir a la
 * cuenta, así que el cliente tiene que rechazar lo que no sea una imagen
 * razonable. El `allowed_formats` del upload preset es la barrera real (Cloudinary
 * ignora en silencio los parámetros no permitidos en una subida unsigned), pero
 * esto evita que la app sea la que mande archivos indebidos.
 */
class CloudinaryUploaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun acepta_los_formatos_de_imagen_permitidos() {
        for (extension in CloudinaryUploader.ALLOWED_EXTENSIONS) {
            val file = temp.newFile("producto.$extension")
            assertNull(
                "el formato $extension deberia ser valido",
                CloudinaryUploader.validate(file)
            )
        }
    }

    @Test
    fun acepta_webp_que_es_el_formato_que_produce_el_compresor() {
        assertTrue("webp" in CloudinaryUploader.ALLOWED_EXTENSIONS)
        assertNull(CloudinaryUploader.validate(temp.newFile("product_1700000000.webp")))
    }

    @Test
    fun rechaza_un_formato_que_no_es_imagen() {
        val file = temp.newFile("documento.pdf")
        val motivo = CloudinaryUploader.validate(file)

        assertTrue("deberia rechazar el formato", motivo != null)
        assertTrue("el motivo deberia mencionar el formato", motivo!!.contains("pdf"))
    }

    @Test
    fun rechaza_un_archivo_que_no_existe() {
        val motivo = CloudinaryUploader.validate(File(temp.root, "no-existe.webp"))

        assertTrue("deberia rechazar un archivo inexistente", motivo != null)
        assertTrue(motivo!!.contains("no existe"))
    }

    @Test
    fun rechaza_un_archivo_que_supera_el_tamano_maximo() {
        val file = temp.newFile("grande.webp")
        // setLength deja un archivo disperso: ocupa el tamaño en disco pero
        // no se escribe nada de verdad.
        RandomAccessFile(file, "rw").use { it.setLength(CloudinaryUploader.MAX_FILE_SIZE_BYTES + 1) }

        val motivo = CloudinaryUploader.validate(file)

        assertTrue("deberia rechazar un archivo demasiado grande", motivo != null)
        assertTrue(motivo!!.contains("máximo"))
    }

    @Test
    fun acepta_un_archivo_justo_en_el_limite() {
        val file = temp.newFile("limite.webp")
        RandomAccessFile(file, "rw").use { it.setLength(CloudinaryUploader.MAX_FILE_SIZE_BYTES) }

        assertNull(CloudinaryUploader.validate(file))
    }

    // ────────────────────────────────────────────────────────────────────────────
    // Qué fallos se pueden reintentar y cuáles no (#11)
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun los_fallos_de_red_y_de_servidor_son_transitorios() {
        // Red caída o timeout: lo reporta el SDK con su código de red.
        assertTrue(
            "un error de red se tiene que reintentar",
            CloudinaryUploader.isTransientFailure(ErrorInfo.NETWORK_ERROR, "Unable to resolve host")
        )
        assertTrue(
            "un timeout se tiene que reintentar",
            CloudinaryUploader.isTransientFailure(ErrorInfo.NETWORK_ERROR, "timeout")
        )
        // El SDK se quedó sin reintentos: es un fallo de red, no de la imagen.
        assertTrue(
            "agotar los reintentos del SDK se tiene que reintentar",
            CloudinaryUploader.isTransientFailure(ErrorInfo.TOO_MANY_ERRORS, "Too many errors")
        )
        // Errores HTTP del servidor.
        assertTrue(
            "un 429 (límite de tasa) se tiene que reintentar",
            CloudinaryUploader.isTransientFailure(
                ErrorInfo.UNKNOWN_ERROR,
                "Server returned unexpected status code - 429 - {}"
            )
        )
        assertTrue(
            "un 500 se tiene que reintentar",
            CloudinaryUploader.isTransientFailure(
                ErrorInfo.UNKNOWN_ERROR,
                "Server returned unexpected status code - 503 - {}"
            )
        )
        assertTrue(
            "un 500 sin código HTTP en el texto también se tiene que reintentar",
            CloudinaryUploader.isTransientFailure(ErrorInfo.UNKNOWN_ERROR, "Internal server error")
        )
    }

    @Test
    fun los_fallos_permanentes_no_se_reintentan() {
        assertFalse(
            "un preset inválido no se reintenta",
            CloudinaryUploader.isTransientFailure(ErrorInfo.UNKNOWN_ERROR, "Preset not found")
        )
        assertFalse(
            "un formato rechazado no se reintenta",
            CloudinaryUploader.isTransientFailure(ErrorInfo.UNKNOWN_ERROR, "File format not allowed")
        )
        assertFalse(
            "un 401 no se reintenta",
            CloudinaryUploader.isTransientFailure(
                ErrorInfo.UNKNOWN_ERROR,
                "Server returned unexpected status code - 401 - {}"
            )
        )
        assertFalse(
            "un 403 no se reintenta",
            CloudinaryUploader.isTransientFailure(
                ErrorInfo.UNKNOWN_ERROR,
                "Server returned unexpected status code - 403 - {}"
            )
        )
        assertFalse(
            "un archivo inexistente no se reintenta",
            CloudinaryUploader.isTransientFailure(ErrorInfo.FILE_DOES_NOT_EXIST, "no such file")
        )
    }
}

/**
 * Tests de los reintentos de la subida a Cloudinary (#11).
 *
 * `MediaManager.get()` es Android y no se puede invocar desde un test
 * unitario, así que la subida se simula con la costura `uploader`: la función
 * que hace UN intento. También la espera entre intentos es inyectable, para
 * que los tests no tarden segundos.
 *
 * Va con Robolectric porque la política de reintentos loguea (y `Log` es de
 * Android).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CloudinaryUploaderRetryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val url = "https://res.cloudinary.com/demo/image/upload/products/111/leche.webp"

    @Test
    fun un_fallo_transitorio_se_reintenta_y_devuelve_la_url() = runTest {
        val file = temp.newFile("producto.webp")
        var intentos = 0

        val resultado = CloudinaryUploader.upload(
            file = file,
            maxAttempts = 3,
            delayBeforeRetry = { },
            uploader = { _, _ ->
                intentos++
                if (intentos == 1) {
                    CloudinaryUploader.Attempt.Failure(
                        ErrorInfo.NETWORK_ERROR,
                        "Unable to resolve host"
                    )
                } else {
                    CloudinaryUploader.Attempt.Success(url)
                }
            }
        )

        assertEquals("tiene que reintentar una vez", 2, intentos)
        assertTrue("tiene que devolver la URL: $resultado", resultado is CloudinaryUploader.Result.Success)
        val exito = resultado as CloudinaryUploader.Result.Success
        assertEquals(url, exito.url)
        assertEquals(2, exito.attempts)
    }

    @Test
    fun si_se_agotan_los_intentos_devuelve_el_fallo_sin_colgarse() = runTest {
        val file = temp.newFile("producto.webp")
        var intentos = 0

        val resultado = CloudinaryUploader.upload(
            file = file,
            maxAttempts = 3,
            delayBeforeRetry = { },
            uploader = { _, _ ->
                intentos++
                CloudinaryUploader.Attempt.Failure(ErrorInfo.NETWORK_ERROR, "sin red")
            }
        )

        assertEquals("tiene que usar los 3 intentos", 3, intentos)
        assertTrue("tiene que devolver un fallo: $resultado", resultado is CloudinaryUploader.Result.Failure)
        val fallo = resultado as CloudinaryUploader.Result.Failure
        assertEquals(3, fallo.attempts)
        assertTrue("el fallo era transitorio", fallo.transient)
        // El motivo del error no se pierde: es lo que evita el "abortar en silencio".
        assertTrue("el motivo tiene que llegar al llamador: ${fallo.message}", fallo.message.contains("sin red"))
        assertEquals(ErrorInfo.NETWORK_ERROR, fallo.code)
    }

    @Test
    fun un_fallo_permanente_no_se_reintenta() = runTest {
        val file = temp.newFile("producto.webp")
        var intentos = 0

        val resultado = CloudinaryUploader.upload(
            file = file,
            maxAttempts = 3,
            delayBeforeRetry = { },
            uploader = { _, _ ->
                intentos++
                CloudinaryUploader.Attempt.Failure(ErrorInfo.UNKNOWN_ERROR, "Preset not found")
            }
        )

        assertEquals("un fallo permanente no se reintenta", 1, intentos)
        assertTrue("tiene que devolver un fallo: $resultado", resultado is CloudinaryUploader.Result.Failure)
        val fallo = resultado as CloudinaryUploader.Result.Failure
        assertEquals(1, fallo.attempts)
        assertFalse("el fallo no era transitorio", fallo.transient)
        assertTrue("el motivo tiene que llegar al llamador: ${fallo.message}", fallo.message.contains("Preset not found"))
    }

    @Test
    fun la_espera_entre_reintentos_crece_con_backoff_exponencial() = runTest {
        val file = temp.newFile("producto.webp")
        val esperas = mutableListOf<Long>()

        CloudinaryUploader.upload(
            file = file,
            maxAttempts = 4,
            delayBeforeRetry = { esperas += it },
            uploader = { _, _ ->
                CloudinaryUploader.Attempt.Failure(ErrorInfo.NETWORK_ERROR, "sin red")
            }
        )

        assertEquals("3 esperas entre 4 intentos", 3, esperas.size)
        assertTrue("la primera espera es la más corta: $esperas", esperas[0] < esperas[1])
        assertTrue("la espera tiene que crecer: $esperas", esperas[1] < esperas[2])
        assertEquals(CloudinaryUploader.BASE_RETRY_DELAY_MS, esperas[0])
    }

    @Test
    fun un_archivo_rechazado_no_intenta_subir_nada() = runTest {
        val file = temp.newFile("documento.pdf")
        var intentos = 0

        val resultado = CloudinaryUploader.upload(
            file = file,
            maxAttempts = 3,
            delayBeforeRetry = { },
            uploader = { _, _ ->
                intentos++
                CloudinaryUploader.Attempt.Success(url)
            }
        )

        assertEquals("un archivo inválido no se sube", 0, intentos)
        assertTrue(resultado is CloudinaryUploader.Result.Failure)
        val fallo = resultado as CloudinaryUploader.Result.Failure
        assertFalse(fallo.transient)
        assertTrue(fallo.message.contains("pdf"))
    }

    @Test
    fun una_excepcion_del_intento_no_revienta_la_subida() = runTest {
        val file = temp.newFile("producto.webp")
        var intentos = 0

        val resultado = CloudinaryUploader.upload(
            file = file,
            maxAttempts = 2,
            delayBeforeRetry = { },
            uploader = { _, _ ->
                intentos++
                throw IllegalStateException("se cayó el servicio")
            }
        )

        assertEquals(2, intentos)
        assertTrue(resultado is CloudinaryUploader.Result.Failure)
        val fallo = resultado as CloudinaryUploader.Result.Failure
        assertTrue(fallo.message.contains("se cayó el servicio"))
    }
}
