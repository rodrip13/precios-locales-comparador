package com.rodrip.precioslocales.comparador.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.rodrip.precioslocales.comparador.data.local.CityGroupPreferences
import com.rodrip.precioslocales.comparador.data.local.dao.LocalComercialDao
import com.rodrip.precioslocales.comparador.data.local.dao.ProductoDao
import com.rodrip.precioslocales.comparador.data.local.dao.RegistroPrecioDao
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.local.model.CSV_EXPORT_HEADER
import com.rodrip.precioslocales.comparador.data.local.model.ProductWithPrice
import com.rodrip.precioslocales.comparador.data.local.model.StoreWithPrice
import com.rodrip.precioslocales.comparador.data.remote.RemoteProductDataSource
import com.rodrip.precioslocales.comparador.data.remote.RemoteUnavailableException
import com.rodrip.precioslocales.comparador.data.util.ImageCompressor
import com.rodrip.precioslocales.comparador.data.util.isAsciiOnly
import com.rodrip.precioslocales.comparador.data.util.matchesQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

/** Resultado de buscar un producto por barcode — indica el origen del dato. */
sealed class ProductLookupResult {
    data class Local(val product: Producto) : ProductLookupResult()
    data class Remote(val product: Producto) : ProductLookupResult()
    object NotFound : ProductLookupResult()

    /** No se pudo consultar la nube: no se sabe si el producto existe o no. */
    object Offline : ProductLookupResult()
}

/**
 * Resultado de la búsqueda por nombre. Con [offline] en true los productos
 * son solo los locales: la nube no respondió por falta de conexión.
 */
data class ProductSearchResults(
    val products: List<Producto>,
    val offline: Boolean = false
)

class MainRepository(
    private val context: Context,
    private val storeDao: LocalComercialDao,
    private val productDao: ProductoDao,
    private val priceDao: RegistroPrecioDao,
    private val remoteDataSource: RemoteProductDataSource? = null,
    val cityGroupPreferences: CityGroupPreferences? = null
) {
    private val TAG = "MainRepository"

    // ── Store operations ──────────────────────────────────────────────────────

    fun getAllStores(): Flow<List<LocalComercial>> = storeDao.getAllStores()
    suspend fun getStoreById(id: Long) = storeDao.getStoreById(id)
    fun searchStores(query: String) = storeDao.searchStores(query)
    fun getStoresByDepartments(depts: List<String>): Flow<List<LocalComercial>> =
        if (depts.isEmpty()) storeDao.getAllStores() else storeDao.getStoresByDepartments(depts)
    suspend fun insertStore(store: LocalComercial) = storeDao.insertStore(store)
    suspend fun updateStore(store: LocalComercial) = storeDao.updateStore(store)
    suspend fun deleteStore(store: LocalComercial) = storeDao.deleteStore(store)

    /**
     * Registros de precio de un local (#7).
     *
     * Al borrar el local, el CASCADE de `price_records.storeId -> stores.id` se lleva
     * TODOS sus registros de precio: el diálogo de confirmación tiene que decir
     * cuántos registros mueren, no cuántos productos tienen precio. Un local puede
     * tener 3 productos con 5 registros de precio en total.
     */
    suspend fun countPriceRecordsForStore(storeId: Long): Int =
        priceDao.countPriceRecordsForStore(storeId)

    /** Busca en Room candidatos duplicados dentro de un radio de ~100 m.  */
    suspend fun findNearbyStoresByName(
        name: String,
        minLat: Double, maxLat: Double,
        minLon: Double, maxLon: Double,
        excludeId: Long = 0L
    ): List<LocalComercial> =
        storeDao.findNearbyByName(name, minLat, maxLat, minLon, maxLon, excludeId)

    /** Flow de departamentos activos del usuario (vacío = todos). */
    fun getActiveDepartmentsFlow(): Flow<Set<String>> =
        cityGroupPreferences?.activeDepartmentsFlow ?: flowOf(emptySet())

    /** Activa/desactiva un departamento en las preferencias del usuario. */
    suspend fun toggleDepartment(dept: String) {
        cityGroupPreferences?.toggleDepartment(dept)
    }

    /** Vuelve al filtro de zonas "todas": se muestran todos los departamentos. */
    suspend fun showAllDepartments() {
        cityGroupPreferences?.clearDepartments()
    }

    // ── Product operations ────────────────────────────────────────────────────

    fun getAllProducts(): Flow<List<Producto>> = productDao.getAllProducts()
    suspend fun getProductById(id: Long) = productDao.getProductById(id)
    fun getProductByIdFlow(id: Long): Flow<Producto?> = productDao.getProductByIdFlow(id)

    /**
     * Busca productos por nombre combinando fuentes local y Firestore.
     * Estrategia de merge:
     *  - Los resultados remotos son la fuente de verdad para imagen y datos.
     *  - Si el barcode del resultado remoto ya existe en Room → se mergea con el id local.
     *  - Si no existe localmente → se presenta como entrada temporal (id=0, sin guardar aún).
     * Se requieren mínimo 4 caracteres para consultar Firebase.
     * Emite primero los resultados locales (rápido) y luego el merge completo.
     */
    fun searchProductsByName(query: String): Flow<ProductSearchResults> = flow {
        if (query.length < 4) {
            emit(ProductSearchResults(emptyList()))
            return@flow
        }

        // 1. Primero emite resultados locales de inmediato para baja latencia
        val localResults = searchLocalOnce(query, 8)
        emit(ProductSearchResults(localResults))

        // 2. Consulta Firestore en paralelo
        val remoteResults = try {
            remoteDataSource?.fetchByName(query) ?: emptyList()
        } catch (e: RemoteUnavailableException) {
            // Sin conexión: se siguen mostrando los resultados locales, pero
            // avisando que la nube no respondió (no es que no haya productos).
            Log.w(TAG, "Sin conexión al buscar por nombre: ${e.message}")
            emit(ProductSearchResults(localResults, offline = true))
            return@flow
        }
        if (remoteResults.isEmpty()) return@flow

        // 3. Merge: para cada resultado remoto, ver si el barcode ya existe en Room
        val merged = mutableListOf<Producto>()
        val seenNames = mutableSetOf<String>()

        remoteResults.forEach { dto ->
            val localByBarcode = dto.barcode.takeIf { it.isNotBlank() }
                ?.let { productDao.getProductByBarcode(it) }

            // No se baja la foto de las sugerencias: se usa la URL remota y la
            // UI la muestra y cachea. Antes cada búsqueda bajaba hasta 8
            // imágenes al almacenamiento permanente del dispositivo y dejaba
            // todas huérfanas salvo la que el usuario elegía.
            val localPhotoUri = localByBarcode?.photoUri

            val merged_product = if (localByBarcode != null) {
                // Merge: usa id local pero datos de la nube (foto/nombre/peso)
                localByBarcode.copy(
                    name = dto.name,
                    weightQuantity = dto.weightQuantity,
                    remoteId = dto.remoteId,
                    remotePhotoUrl = dto.photoUrl,
                    photoUri = localPhotoUri ?: localByBarcode.photoUri
                )
            } else {
                // Sin barcode local: entrada temporal (id=0), no se guarda aún en Room
                Producto(
                    id = 0L,
                    barcode = dto.barcode.takeIf { it.isNotBlank() },
                    name = dto.name,
                    weightQuantity = dto.weightQuantity,
                    photoUri = localPhotoUri,
                    remoteId = dto.remoteId,
                    remotePhotoUrl = dto.photoUrl
                )
            }
            if (seenNames.add(dto.name.lowercase())) {
                merged.add(merged_product)
            }
        }

        // 4. Agrega resultados locales que no aparecieron en el remoto (sin remoteId)
        localResults.forEach { local ->
            val nameKey = local.name.lowercase()
            if (seenNames.add(nameKey)) {
                merged.add(local)
            }
        }

        emit(ProductSearchResults(merged.sortedBy { it.name }))
    }

    /**
     * Estrategia First-Local:
     * 1. Busca en Room → retorna Local
     * 2. Si no existe → consulta Firestore → descarga imagen → cachea en Room → retorna Remote
     */
    suspend fun findProductByBarcode(barcode: String): ProductLookupResult {
        val local = productDao.getProductByBarcode(barcode)
        if (local != null) return ProductLookupResult.Local(local)

        val remote = try {
            remoteDataSource?.fetchByBarcode(barcode) ?: return ProductLookupResult.NotFound
        } catch (e: RemoteUnavailableException) {
            // Sin conexión no se puede saber si el producto existe: se informa
            // el error de red, no un falso "no encontrado".
            Log.w(TAG, "Sin conexión al buscar el producto $barcode: ${e.message}")
            return ProductLookupResult.Offline
        }

        val localPhotoUri = remote.photoUrl?.let { url ->
            Log.d(TAG, "Descargando foto para producto encontrado en la nube: $url")
            ImageCompressor.downloadAndSave(context, url)
        }
        val cached = Producto(
            barcode = remote.barcode,
            name = remote.name,
            weightQuantity = remote.weightQuantity,
            photoUri = localPhotoUri,
            remoteId = remote.remoteId,
            remotePhotoUrl = remote.photoUrl
        )
        val newId = productDao.insertProduct(cached)
        return ProductLookupResult.Remote(cached.copy(id = newId))
    }

    suspend fun getProductByBarcode(barcode: String) = productDao.getProductByBarcode(barcode)

    /**
     * Producto con ese barcode que no sea el indicado (#8): sirve para avisar que el
     * código ya pertenece a otra ficha antes de guardar, en vez de que reviente el
     * índice único.
     */
    suspend fun getProductByBarcodeExcluding(barcode: String, excludeId: Long) =
        productDao.getProductByBarcodeExcluding(barcode, excludeId)
    /**
     * Busqueda de productos por nombre o codigo de barras (#12).
     *
     * Son dos caminos que se fusionan:
     *  - SQL: `LIKE` por nombre y coincidencia exacta por barcode. La parte del
     *    barcode lleva `barcode != ''` para que use el indice parcial de WS-4
     *    (`index_products_barcode`). El `LIKE` de SQLite ya ignora mayusculas
     *    para ASCII.
     *  - Memoria: los productos cuyo nombre tiene acentos, filtrados con la
     *    normalizacion compartida. Es lo unico que ignora acentos: SQLite no
     *    los compara, asi que sin esta pasada buscar "limon" no encontraria
     *    "Limon".
     *
     * El catalogo local es chico, asi que la pasada en memoria es barata.
     */
    fun searchProducts(query: String): Flow<List<Producto>> {
        val q = query.trim()
        return combine(
            productDao.searchProducts(q),
            productDao.getAllProducts()
        ) { porSql, catalogo ->
            val conAcentos = catalogo
                .filter { !isAsciiOnly(it.name) && matchesQuery(it.name, it.barcode, q) }
            (porSql + conAcentos).distinctBy { it.id }.sortedBy { it.name }
        }
    }

    /** Parte local de la busqueda por nombre: una sola emision, con tope. */
    private suspend fun searchLocalOnce(query: String, limit: Int): List<Producto> {
        val q = query.trim()
        val porSql = productDao.searchProductsOnce(q)
        val conAcentos = productDao.getAllProducts().first()
            .filter { !isAsciiOnly(it.name) && matchesQuery(it.name, it.barcode, q) }
        return (porSql + conAcentos).distinctBy { it.id }.sortedBy { it.name }.take(limit)
    }

    fun getProductsWithPricesByStore(storeId: Long): Flow<List<ProductWithPrice>> =
        productDao.getProductsWithPricesByStore(storeId)
    suspend fun insertProduct(product: Producto) = productDao.insertProduct(prepareForSave(product))
    suspend fun updateProduct(product: Producto) = productDao.updateProduct(prepareForSave(product))

    /**
     * Prepara el producto antes de guardarlo en Room.
     *
     * - El barcode se guarda canónico (sin espacios). El pull busca por el
     *   barcode remoto y tiene que encontrar el producto local: si el local
     *   quedó con espacios, el pull no lo encuentra e inserta un segundo
     *   producto. El push también deriva el id del documento de ahí.
     * - Si el producto no tiene foto local pero sí una foto remota, la baja al
     *   dispositivo: es el caso de un producto elegido del autocompletado, que
     *   muestra la URL remota (sin descargar nada) y baja la imagen recién
     *   cuando el usuario guarda. Así el resto de las sugerencias no dejan
     *   archivos huérfanos en el almacenamiento, y el producto guardado queda
     *   con su foto en disco, que es lo que necesita el push a la nube (sin
     *   foto local el push se rechaza).
     */
    private suspend fun prepareForSave(product: Producto): Producto {
        val withPhoto = withLocalPhoto(product)
        val trimmed = withPhoto.barcode?.trim()
        val barcode = if (!trimmed.isNullOrEmpty()) trimmed else withPhoto.barcode
        return if (barcode == withPhoto.barcode) withPhoto else withPhoto.copy(barcode = barcode)
    }

    private suspend fun withLocalPhoto(product: Producto): Producto {
        val photoUri = product.photoUri
        if (photoUri != null) {
            // Una foto de galería (`content://`) es un permiso revocable que no
            // sobrevive al reinicio del proceso: persistirla deja la ficha con
            // una foto rota (#10). Se copia a `filesDir/images` y se guarda esa
            // ruta; si la copia falla, se guarda sin foto. El `content://`
            // nunca llega a la base.
            if (photoUri.startsWith("content://")) {
                val local = ImageCompressor.preparePhotoForSave(context, Uri.parse(photoUri))
                if (local == null) {
                    Log.w(TAG, "No se pudo copiar la foto de galería: se guarda sin foto")
                }
                return product.copy(photoUri = local)
            }
            // Ya tiene foto local. Solo se normaliza el caso de que sea una URL.
            if (!photoUri.startsWith("http://") && !photoUri.startsWith("https://")) return product
            val local = ImageCompressor.downloadAndSave(context, photoUri) ?: return product
            return product.copy(photoUri = local)
        }

        val remotePhotoUrl = product.remotePhotoUrl ?: return product
        val local = ImageCompressor.downloadAndSave(context, remotePhotoUrl) ?: return product
        return product.copy(photoUri = local)
    }

    /**
     * Borra el producto y su foto local (#10).
     *
     * La foto es un archivo propio de la app (en `filesDir/images`): si no se
     * borra, queda huérfana en el disco para siempre.
     *
     * Primero se borra la fila y después el archivo: el borrado de la foto
     * nunca puede hacer fallar el borrado del producto. Si el archivo no se
     * puede borrar, queda logueado y el producto ya está borrado igual.
     */
    suspend fun deleteProduct(product: Producto) {
        productDao.deleteProduct(product)
        deleteProductPhoto(product.photoUri)
    }

    /**
     * Borra la foto del producto si es un archivo propio de la app.
     *
     * Guardas: solo se borra lo que está dentro de `filesDir/images`. Nunca un
     * `content://`, nunca una URL y nunca un archivo de otra parte del
     * dispositivo. La comparación es por ruta canónica (no por sufijo).
     */
    private suspend fun deleteProductPhoto(photoUri: String?) {
        val path = photoUri?.trim().orEmpty()
        if (!ImageCompressor.isLocalImageFile(context, path)) return
        withContext(Dispatchers.IO) {
            try {
                val file = File(path).canonicalFile
                if (file.exists() && !file.delete()) {
                    Log.w(TAG, "No se pudo borrar la foto del producto: $path")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error borrando la foto del producto $path: ${e.message}")
            }
        }
    }

    // ── Price operations ──────────────────────────────────────────────────────

    fun getPriceHistoryForProduct(productId: Long) = priceDao.getPriceHistoryForProduct(productId)
    fun getPriceHistoryForProductAtStore(productId: Long, storeId: Long) =
        priceDao.getPriceHistoryForProductAtStore(productId, storeId)
    suspend fun getCheapestPriceForProduct(productId: Long) = priceDao.getCheapestPriceForProduct(productId)
    fun getStoresWithPricesForProduct(productId: Long): Flow<List<StoreWithPrice>> =
        priceDao.getStoresWithPricesForProduct(productId)
    suspend fun insertPriceRecord(record: RegistroPrecio) = priceDao.insertPriceRecord(record)
    suspend fun deletePriceRecord(record: RegistroPrecio) = priceDao.deletePriceRecord(record)

    /**
     * Exporta los precios a un CSV y devuelve la Uri para compartirlo.
     *
     * La escritura del archivo va en Dispatchers.IO (es I/O de disco) y cada
     * campo de texto va escapado: un nombre de producto con coma o comillas
     * partía el archivo en columnas de más.
     */
    suspend fun exportDataToCsv(context: Context): Uri? = withContext(Dispatchers.IO) {
        val records = priceDao.getAllRecordsForExport()
        if (records.isEmpty()) return@withContext null
        val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        val sb = StringBuilder()
        sb.append(CSV_EXPORT_HEADER).append('\n')
        for (record in records) {
            sb.append(record.toCsvLine(dateFormat)).append('\n')
        }
        try {
            val file = File(context.cacheDir, "precios_locales_${System.currentTimeMillis()}.csv")
            FileOutputStream(file).use { it.write(sb.toString().toByteArray()) }
            FileProvider.getUriForFile(context, "com.rodrip.precioslocales.comparador.fileprovider", file)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}
