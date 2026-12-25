package com.rodrip.precioslocales.comparador.data.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Utilidad para comprimir y descargar imágenes.
 */
object ImageCompressor {

    private const val TAG = "ImageCompressor"
    private const val MAX_DIMENSION = 400
    private const val WEBP_QUALITY = 60
    private const val JPEG_QUALITY = 90

    private val client by lazy { OkHttpClient() }

    /**
     * Carpeta donde viven las imágenes de los productos.
     *
     * Va en `filesDir` y no en `cacheDir`: la foto queda referenciada en la base
     * de datos, así que tiene que sobrevivir a que el sistema limpie la caché.
     */
    private fun imagesDir(context: Context): File =
        File(context.filesDir, "images").apply { if (!exists()) mkdirs() }

    /**
     * Escala y comprime una imagen a WebP.
     * Pensado para el archivo temporal que se sube a Cloudinary: llamarlo desde
     * un contexto de I/O (decodificar y comprimir una imagen bloquea).
     */
    fun compress(context: Context, uri: Uri): File? {
        return try {
            val original = openImageStream(context, uri)?.use { BitmapFactory.decodeStream(it) }
                ?: return null

            val scaled = scaleBitmap(original)
            val outFile = File(imagesDir(context), "product_${System.currentTimeMillis()}.webp")
            FileOutputStream(outFile).use { out ->
                @Suppress("DEPRECATION")
                scaled.compress(Bitmap.CompressFormat.WEBP, WEBP_QUALITY, out)
            }

            if (scaled != original) scaled.recycle()
            original.recycle()
            outFile
        } catch (e: Exception) {
            Log.e(TAG, "Error comprimiendo: ${e.message}")
            null
        }
    }

    /**
     * Abre la imagen sea cual sea su origen.
     *
     * Lo que se persiste en `photoUri` es una ruta absoluta de `filesDir/images`,
     * sin esquema. `ContentResolver.openInputStream` solo resuelve `content://`,
     * `file://` y `android.resource://`: una ruta "pelada" le revienta con
     * `FileNotFoundException`, `compress` se comía la excepción y la subida a
     * Cloudinary de una foto persistida fallaba siempre.
     *
     * El criterio es "no tiene `://`" y no `scheme == null`: en una ruta de
     * Windows (`C:\...`) el parser de Uri ve la letra de la unidad como esquema.
     */
    internal fun openImageStream(context: Context, uri: Uri): InputStream? {
        val raw = uri.toString()
        if (!raw.contains("://")) {
            val file = File(raw)
            if (!file.isFile) {
                Log.w(TAG, "La foto persistida ya no existe: $raw")
                return null
            }
            return FileInputStream(file)
        }
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            // Una URL remota no es una foto local: no hay nada que comprimir.
            Log.w(TAG, "photoUri es una URL remota, no un archivo local: $raw")
            return null
        }
        return context.contentResolver.openInputStream(uri)
    }

    suspend fun downloadAndSave(context: Context, url: String): String? = withContext(Dispatchers.IO) {
        Log.d(TAG, "Intentando descargar: $url")
        try {
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()
            
            if (!response.isSuccessful) {
                Log.e(TAG, "Descarga fallida: ${response.code}")
                return@withContext null
            }
            
            val body = response.body ?: return@withContext null
            val file = File(imagesDir(context), "prod_${UUID.randomUUID()}.webp")
            
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            
            Log.d(TAG, "Imagen guardada en: ${file.absolutePath}")
            file.absolutePath // Retornamos la ruta absoluta, es más segura
        } catch (e: Exception) {
            Log.e(TAG, "Error en downloadAndSave: ${e.message}")
            null
        }
    }

    /**
     * Guarda un bitmap ya recortado (por ejemplo, el primer plano de la
     * segmentación) en `filesDir/images` y devuelve su ruta.
     * La compresión va en I/O: es la parte pesada.
     */
    suspend fun saveBitmap(context: Context, bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        val file = File(imagesDir(context), "prod_${UUID.randomUUID()}.jpg")
        try {
            val ok = FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            if (!ok) {
                // El archivo quedó vacío: no sirve de nada y sería un huérfano.
                runCatching { file.delete() }
                return@withContext null
            }
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Error guardando la imagen recortada: ${e.message}")
            // Se borra el archivo a medio guardar: si no, queda un huérfano en
            // la carpeta de imágenes.
            runCatching { file.delete() }
            null
        }
    }

    /**
     * Copia la imagen original a `filesDir/images` y devuelve su ruta.
     * Es el fallback cuando la segmentación falla: la foto del usuario no se
     * puede perder, y la original tampoco puede quedar en la caché.
     */
    suspend fun copyOriginal(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        val file = File(imagesDir(context), "prod_${UUID.randomUUID()}.jpg")
        try {
            // Si el resolver no puede abrir la foto (permiso revocado, archivo
            // borrado) no se crea ningún archivo.
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
            input.use { inputStream ->
                file.outputStream().use { output ->
                    inputStream.copyTo(output)
                }
            }
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Error copiando la imagen original: ${e.message}")
            // Se borra el archivo a medio copiar: si no, queda un huérfano
            // (vacío o truncado) en la carpeta de imágenes.
            runCatching { file.delete() }
            null
        }
    }

    /**
     * Deja la foto lista para guardarse y devuelve EXACTAMENTE el valor que se
     * persiste en `photoUri` (#10).
     *
     * Garantía: nunca devuelve un `content://` de galería ni una URL. Si la
     * copia falla devuelve null y el producto se guarda sin foto: un
     * `content://` es un permiso revocable que no sobrevive al reinicio del
     * proceso, así que persistirlo deja la ficha con la foto rota.
     *
     * La copia va en I/O (es la parte pesada).
     */
    suspend fun preparePhotoForSave(context: Context, sourceUri: Uri): String? {
        val copied = copyOriginal(context, sourceUri) ?: return null
        if (!isLocalImageFile(context, copied)) {
            Log.w(TAG, "La copia de la foto quedó fuera de filesDir/images: $copied")
            return null
        }
        return copied
    }

    /**
     * ¿La ruta apunta a un archivo de la carpeta de imágenes de la app?
     *
     * La comparación es por ruta canónica, no por sufijo: un
     * ".../images/../otro.jpg" no cuela. También rechaza los `content://` de
     * galería y las URLs: no son archivos propios y no se tocan.
     */
    fun isLocalImageFile(context: Context, path: String?): Boolean {
        val candidate = path?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        if (candidate.startsWith("content://") ||
            candidate.startsWith("http://") ||
            candidate.startsWith("https://")
        ) return false
        val imagesPath = canonicalPath(File(context.filesDir, "images")) ?: return false
        val filePath = canonicalPath(File(candidate)) ?: return false
        // La barra final evita que ".../images2/x.jpg" pase por ".../images".
        return filePath.startsWith(imagesPath + File.separator)
    }

    /** Ruta canónica del archivo, o null si el sistema no la puede resolver. */
    private fun canonicalPath(file: File): String? = try {
        file.canonicalPath
    } catch (e: IOException) {
        Log.w(TAG, "No se pudo resolver la ruta canónica de ${file.path}: ${e.message}")
        null
    }

    private fun scaleBitmap(original: Bitmap): Bitmap {
        val w = original.width
        val h = original.height
        if (w <= MAX_DIMENSION && h <= MAX_DIMENSION) return original
        val ratio = w.toFloat() / h.toFloat()
        val (newW, newH) = if (w > h) MAX_DIMENSION to (MAX_DIMENSION / ratio).toInt() else (MAX_DIMENSION * ratio).toInt() to MAX_DIMENSION
        return Bitmap.createScaledBitmap(original, newW, newH, true)
    }
}
