package com.rodrip.precioslocales.comparador.data.util

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * La foto que se persiste nunca puede ser un `content://` de galería (#10).
 *
 * Un `content://` es un permiso revocable: el sistema puede dejar de dárnoslo
 * en cualquier momento (reinicio del proceso, revocación de la galería) y la
 * ficha queda con una foto rota. Lo que se guarda tiene que ser un archivo
 * propio de la app, en `filesDir/images`.
 */
@RunWith(RobolectricTestRunner::class)
class ImageCompressorPhotoTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Uri de galería: es el caso que nunca se puede persistir. */
    private val galleryUri: Uri = Uri.parse("content://media/external/images/media/42")

    // ────────────────────────────────────────────────────────────────────────────
    // 1) Si la copia falla, NO se devuelve el content:// (queda null)
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun si_la_copia_falla_no_devuelve_el_content_uri() = runTest {
        // El resolver no puede abrir la foto (permiso revocado o foto borrada).
        Shadows.shadowOf(context.contentResolver).registerInputStream(
            galleryUri,
            object : InputStream() {
                override fun read(): Int = throw IOException("sin permiso de lectura")
            }
        )

        val resultado = ImageCompressor.preparePhotoForSave(context, galleryUri)

        assertNull(
            "si la copia falla no se puede persistir un content:// de galería",
            resultado
        )
    }

    @Test
    fun si_el_resolver_no_abre_la_foto_no_devuelve_el_content_uri() = runTest {
        // Sin registrar el stream: el resolver de Robolectric devuelve un
        // stream que revienta al leerlo.
        val resultado = ImageCompressor.preparePhotoForSave(context, galleryUri)

        assertNull(
            "si la copia falla no se puede persistir un content:// de galería",
            resultado
        )
    }

    @Test
    fun si_la_copia_falla_no_queda_un_archivo_a_medio_copiar() = runTest {
        Shadows.shadowOf(context.contentResolver).registerInputStream(
            galleryUri,
            object : InputStream() {
                override fun read(): Int = throw IOException("sin permiso de lectura")
            }
        )

        ImageCompressor.preparePhotoForSave(context, galleryUri)

        val dir = File(context.filesDir, "images")
        val archivos = dir.listFiles()?.toList().orEmpty()
        assertTrue("no tiene que quedar ningún archivo huérfano: $archivos", archivos.isEmpty())
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 2) Si la copia funciona, lo que se guarda es el archivo de filesDir
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun si_la_copia_funciona_devuelve_la_ruta_del_archivo_en_files_dir() = runTest {
        Shadows.shadowOf(context.contentResolver).registerInputStream(
            galleryUri,
            "contenido-de-la-foto".byteInputStream()
        )

        val resultado = ImageCompressor.preparePhotoForSave(context, galleryUri)

        assertNotNull("la copia tiene que haber funcionado", resultado)
        assertFalse("no puede ser un content://", resultado!!.startsWith("content://"))

        val archivo = File(resultado)
        assertTrue("el archivo tiene que existir", archivo.exists())
        assertEquals(
            "tiene que estar en filesDir/images",
            File(context.filesDir, "images").canonicalPath,
            archivo.canonicalFile.parentFile?.canonicalPath
        )
        assertTrue(
            "tiene que tener el contenido copiado",
            archivo.readText() == "contenido-de-la-foto"
        )
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 3) Guardas de la ruta: solo los archivos propios de la app
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun no_reconoce_como_archivo_propio_un_content_o_una_url() {
        assertFalse(ImageCompressor.isLocalImageFile(context, "content://media/external/images/media/42"))
        assertFalse(ImageCompressor.isLocalImageFile(context, "https://res.cloudinary.com/x/foto.jpg"))
        assertFalse(ImageCompressor.isLocalImageFile(context, "http://res.cloudinary.com/x/foto.jpg"))
        assertFalse(ImageCompressor.isLocalImageFile(context, null))
        assertFalse(ImageCompressor.isLocalImageFile(context, ""))
    }

    @Test
    fun no_reconoce_como_archivo_propio_algo_que_esta_fuera_de_la_carpeta_de_imagenes() {
        val fuera = File(context.filesDir, "otra-carpeta/foto.jpg")
        assertFalse(ImageCompressor.isLocalImageFile(context, fuera.absolutePath))
        // Una carpeta con prefijo parecido tampoco cuenta.
        val casi = File(context.filesDir, "images2/foto.jpg")
        assertFalse(ImageCompressor.isLocalImageFile(context, casi.absolutePath))
    }

    @Test
    fun reconoce_como_archivo_propio_al_que_esta_en_la_carpeta_de_imagenes() {
        val dir = File(context.filesDir, "images").apply { mkdirs() }
        val foto = File(dir, "prod_test.jpg").apply { writeText("x") }

        assertTrue(ImageCompressor.isLocalImageFile(context, foto.absolutePath))
    }

    // ────────────────────────────────────────────────────────────────────────────
    // 4) Abrir la foto persistida: ruta absoluta sin esquema (#10)
    //
    // Lo que se guarda en photoUri es una ruta de filesDir/images, sin esquema.
    // El ContentResolver solo resuelve content://, file:// y android.resource://,
    // así que pasársela a él reventaba con FileNotFoundException y la subida a
    // Cloudinary de cualquier foto persistida fallaba.
    // ────────────────────────────────────────────────────────────────────────────

    @Test
    fun abre_una_ruta_absoluta_sin_esquema_como_archivo() {
        val dir = File(context.filesDir, "images").apply { mkdirs() }
        val foto = File(dir, "prod_persistida.jpg").apply { writeText("contenido-persistido") }

        val stream = ImageCompressor.openImageStream(context, Uri.parse(foto.absolutePath))

        assertNotNull("una foto persistida tiene que poder abrirse", stream)
        assertEquals("contenido-persistido", stream!!.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    @Test
    fun una_ruta_sin_esquema_que_no_existe_devuelve_null() {
        val inexistente = File(context.filesDir, "images/prod_que_no_existe.jpg").absolutePath

        assertNull(
            "si el archivo ya no está, no hay nada que abrir",
            ImageCompressor.openImageStream(context, Uri.parse(inexistente))
        )
    }

    @Test
    fun un_content_uri_sigue_yendo_al_resolver() {
        Shadows.shadowOf(context.contentResolver).registerInputStream(
            galleryUri,
            "contenido-de-galeria".byteInputStream()
        )

        val stream = ImageCompressor.openImageStream(context, galleryUri)

        assertNotNull("un content:// sigue resolviéndose por el ContentResolver", stream)
        assertEquals("contenido-de-galeria", stream!!.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    @Test
    fun una_url_remota_no_se_abre_como_archivo() {
        assertNull(
            "una URL en photoUri no es una foto local que se pueda comprimir",
            ImageCompressor.openImageStream(context, Uri.parse("https://res.cloudinary.com/x/foto.jpg"))
        )
    }
}
