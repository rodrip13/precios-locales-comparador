package com.rodrip.precioslocales.comparador.data.remote

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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
}
