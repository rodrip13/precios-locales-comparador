package com.rodrip.precioslocales.comparador.ui.products

import android.database.sqlite.SQLiteConstraintException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.R
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.ui.UiMessage
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.local.model.ProductWithPrice
import com.rodrip.precioslocales.comparador.data.local.model.StoreWithPrice
import com.rodrip.precioslocales.comparador.data.repository.MainRepository
import com.rodrip.precioslocales.comparador.data.repository.ProductLookupResult
import com.rodrip.precioslocales.comparador.data.repository.ProductSearchResults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Tolerancia para comparar precios: evita duplicar filas por ruido de coma flotante. */
private const val PRICE_EPSILON = 0.001

/** Tope de flows cacheados por tipo (política LRU, ver [FlowCache]). */
private const val MAX_CACHED_FLOWS = 32

/** Clave del historial de precios: el mismo producto tiene un historial por local. */
private data class PriceHistoryKey(val productId: Long, val storeId: Long)

/**
 * Cache de flows por id (issue #9).
 *
 * Antes, cada llamada a `getPriceHistory` (y compañía) creaba un StateFlow NUEVO:
 * si el composable se olvidaba del `remember`, cada recomposición reiniciaba la
 * suscripción a Room y la pantalla volvía a su estado "cargando" (el flash de
 * "no hay precios"). Con el cache, el mismo id devuelve SIEMPRE la misma instancia,
 * así que recomponer no puede crear un flow nuevo ni siquiera sin `remember`.
 *
 * Política de tamaño: LRU con un tope de [MAX_CACHED_FLOWS] entradas por tipo.
 * Cada entrada es un StateFlow con `WhileSubscribed(5000)`: cuando la pantalla se
 * va, el flujo deja de estar suscrito a Room y lo que queda en el mapa es solo el
 * objeto. El tope evita que el mapa crezca sin límite si el usuario recorre
 * muchos locales o productos.
 */
private class FlowCache<K : Any, V : Any>(private val maxSize: Int) {

    // accessOrder = true → el orden de acceso es el de uso (LRU).
    private val flows = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > maxSize
    }

    /** Devuelve el flow cacheado del id o lo crea (una sola vez por id). */
    @Synchronized
    fun getOrPut(key: K, create: (K) -> V): V = flows.getOrPut(key) { create(key) }
}

/** Origen del producto encontrado al escanear un barcode */
enum class ProductSource { LOCAL, REMOTE, NOT_FOUND, OFFLINE }

data class ScannedProductState(
    val product: Producto? = null,
    val source: ProductSource = ProductSource.NOT_FOUND
)

class ProductViewModel(private val repository: MainRepository) : ViewModel() {

    val stores: StateFlow<List<LocalComercial>> = repository.getAllStores()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // ── Flows cacheados por id (issue #9) ───────────────────────────────────
    //
    // El mismo id tiene que devolver SIEMPRE el mismo StateFlow. Si no, una
    // recomposición que se olvide del `remember` crea un flow nuevo, reinicia la
    // suscripción a Room y vuelve a aparecer el flash de "cargando"/"vacío".
    private val productsWithPricesByStore =
        FlowCache<Long, StateFlow<List<ProductWithPrice>>>(MAX_CACHED_FLOWS)
    private val storesWithPricesForProduct =
        FlowCache<Long, StateFlow<List<StoreWithPrice>>>(MAX_CACHED_FLOWS)
    private val priceHistory =
        FlowCache<PriceHistoryKey, StateFlow<List<RegistroPrecio>?>>(MAX_CACHED_FLOWS)
    private val productsById =
        FlowCache<Long, StateFlow<Producto?>>(MAX_CACHED_FLOWS)

    fun getProductsWithPricesByStore(storeId: Long): StateFlow<List<ProductWithPrice>> =
        productsWithPricesByStore.getOrPut(storeId) {
            repository.getProductsWithPricesByStore(storeId)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(5000),
                    initialValue = emptyList()
                )
        }

    fun getStoresWithPricesForProduct(productId: Long): StateFlow<List<StoreWithPrice>> =
        storesWithPricesForProduct.getOrPut(productId) {
            repository.getStoresWithPricesForProduct(productId)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(5000),
                    initialValue = emptyList()
                )
        }

    // initialValue = null → distinguishes "loading" from "truly empty" (emptyList).
    // This prevents the false empty-state flash while Room emits the first result.
    fun getPriceHistory(productId: Long, storeId: Long): StateFlow<List<RegistroPrecio>?> =
        priceHistory.getOrPut(PriceHistoryKey(productId, storeId)) {
            repository.getPriceHistoryForProductAtStore(productId, storeId)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(5000),
                    initialValue = null
                )
        }

    fun searchProducts(query: String): Flow<List<Producto>> = repository.searchProducts(query)

    // ── Búsqueda por nombre para autocompletado ───────────────────────────────

    private val _nameQuery = MutableStateFlow("")

    /** Actualiza la query de búsqueda por nombre. Emite sugerencias a partir del 4° carácter. */
    fun onNameQueryChanged(query: String) {
        _nameQuery.value = query
    }

    /** Producto seleccionado desde las sugerencias de nombre. Se limpia tras consumirlo. */
    private val _selectedNameSuggestion = MutableStateFlow<Producto?>(null)
    val selectedNameSuggestion: StateFlow<Producto?> = _selectedNameSuggestion

    fun selectNameSuggestion(product: Producto) {
        _selectedNameSuggestion.value = product
    }

    fun clearSelectedNameSuggestion() {
        _selectedNameSuggestion.value = null
    }

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    private val nameSuggestionsFlow: Flow<ProductSearchResults> = _nameQuery
        .debounce(300L)
        .filter { it.length >= 4 }
        .flatMapLatest { query -> repository.searchProductsByName(query) }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    /** Sugerencias de nombre (locales y de la nube). */
    val nameSuggestions: StateFlow<List<Producto>> = nameSuggestionsFlow
        .map { it.products }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    /**
     * True cuando la última búsqueda por nombre no pudo consultar la nube:
     * las sugerencias son solo locales y hay que avisarle al usuario.
     */
    val nameSuggestionsOffline: StateFlow<Boolean> = nameSuggestionsFlow
        .map { it.offline }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )

    // ── Escaneo de barcode ────────────────────────────────────────────────────

    private val _scannedProductState = MutableStateFlow(ScannedProductState())
    val scannedProductState: StateFlow<ScannedProductState> = _scannedProductState

    /** Compatibilidad con código existente */
    val scannedProduct: StateFlow<Producto?> get() = MutableStateFlow(_scannedProductState.value.product)

    fun searchProductByBarcode(barcode: String) {
        viewModelScope.launch {
            val result = repository.findProductByBarcode(barcode)
            _scannedProductState.value = when (result) {
                is ProductLookupResult.Local -> ScannedProductState(result.product, ProductSource.LOCAL)
                is ProductLookupResult.Remote -> ScannedProductState(result.product, ProductSource.REMOTE)
                is ProductLookupResult.NotFound -> ScannedProductState(null, ProductSource.NOT_FOUND)
                is ProductLookupResult.Offline -> ScannedProductState(null, ProductSource.OFFLINE)
            }
        }
    }

    fun clearScannedProduct() {
        _scannedProductState.value = ScannedProductState()
    }

    // ── Guardar producto con precio ───────────────────────────────────────────

    /**
     * Último precio registrado del producto en el local indicado.
     * null si ese producto todavía no tiene precios en ese local.
     */
    suspend fun getLastPriceAtStore(productId: Long, storeId: Long): Double? =
        repository.getPriceHistoryForProductAtStore(productId, storeId).first().firstOrNull()?.price

    /**
     * Guarda el producto (nuevo o edición) con su precio.
     *
     * El flujo queda deliberadamente en este orden para que WS-4 enganche el
     * chequeo de colisión de barcode (issue #8) en un solo punto, sin reescribir
     * esta función:
     *
     *   1. validaciones → 2. barcode → 3. armar el producto →
     *   4. decidir si va fila al historial → 5. guardar
     *
     * @param onError recibe el motivo si el guardado no se puede completar.
     */
    fun saveProductWithPrice(
        storeId: Long,
        productId: Long = 0,
        barcode: String?,
        name: String,
        weightQuantity: String,
        photoUri: String?,
        price: Double,
        remoteId: String? = null,
        remotePhotoUrl: String? = null,
        /**
         * `true` cuando el usuario ya vio que el barcode es de otro producto y
         * confirmó que quiere actualizarlo. Sin esta confirmación, un alta con
         * barcode repetido NO guarda nada y avisa por [onBarcodeConflict].
         */
        mergeExistingBarcode: Boolean = false,
        /**
         * Se llama cuando el alta choca con un barcode que ya es de otro
         * producto. Trae el producto dueño para que la pantalla pueda
         * mostrarle al usuario qué se va a actualizar.
         */
        onBarcodeConflict: (Producto) -> Unit = {},
        onError: (UiMessage) -> Unit = {},
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            // ── 1. Validaciones ────────────────────────────────────────────
            if (name.isBlank()) {
                onError(UiMessage(R.string.error_product_name_required))
                return@launch
            }
            if (price <= 0.0) {
                onError(UiMessage(R.string.error_product_price_required))
                return@launch
            }
            if (storeId <= 0L) {
                onError(UiMessage(R.string.error_product_store_required))
                return@launch
            }

            // ── 2. Barcode ──────────────────────────────────────────────────
            // El barcode se guarda SIEMPRE canónico (sin espacios): es la forma en que lo
            // busca el sync (WS-1) y en que se compara contra lo que ya está guardado.
            // Comparar el valor crudo dejaría pasar colisiones: " 111111 " y "111111"
            // son el mismo producto.
            val canonicalBarcode = barcode?.trim()?.takeIf { it.isNotEmpty() }

            // Chequeo de colisión (#8): si ese barcode ya es de OTRO producto, no se
            // guarda nada. Sin este chequeo, el índice único de la migración 4→5
            // revienta el guardado con una SQLiteConstraintException.
            if (productId != 0L && canonicalBarcode != null) {
                val dueno = repository.getProductByBarcodeExcluding(canonicalBarcode, productId)
                if (dueno != null) {
                    onError(
                        UiMessage(
                            R.string.error_product_barcode_exists,
                            listOf(canonicalBarcode, dueno.name)
                        )
                    )
                    return@launch
                }
            }

            // ── 3. Armado del producto ─────────────────────────────────────
            // Se parte siempre del producto existente: reconstruir la entidad
            // desde cero pierde remoteId, remotePhotoUrl y createdAt.
            //
            // En el alta, un barcode que ya existe es un conflicto: antes se
            // pisaba el producto ajeno en silencio (nombre, cantidad y foto) y
            // el usuario creía que estaba creando uno nuevo. Ahora no se guarda
            // nada hasta que confirme con `mergeExistingBarcode`.
            val existingByBarcode = if (productId == 0L && canonicalBarcode != null) {
                repository.getProductByBarcode(canonicalBarcode)
            } else {
                null
            }
            if (existingByBarcode != null && !mergeExistingBarcode) {
                onBarcodeConflict(existingByBarcode)
                return@launch
            }

            val existing = when {
                productId != 0L -> repository.getProductById(productId)
                else -> existingByBarcode
            }

            val updated = existing?.copy(
                barcode = canonicalBarcode ?: existing.barcode,
                name = name,
                weightQuantity = weightQuantity,
                photoUri = photoUri ?: existing.photoUri,
                remoteId = remoteId ?: existing.remoteId,
                remotePhotoUrl = remotePhotoUrl ?: existing.remotePhotoUrl
            ) ?: Producto(
                barcode = canonicalBarcode,
                name = name,
                weightQuantity = weightQuantity,
                photoUri = photoUri,
                remoteId = remoteId,
                remotePhotoUrl = remotePhotoUrl
            )

            // ── 4. ¿Hace falta sumar una fila al historial? ─────────────────
            // Solo si el precio cambió para ESTE local (el elegido al guardar).
            // Un producto nuevo no tiene historial: siempre suma.
            val lastPrice = existing?.let {
                repository.getPriceHistoryForProductAtStore(it.id, storeId).first().firstOrNull()?.price
            }
            val needsPriceRecord = lastPrice == null ||
                abs(lastPrice - price) > PRICE_EPSILON

            // ── 5. Guardado ────────────────────────────────────────────────
            try {
                val savedId = if (existing != null) {
                    repository.updateProduct(updated)
                    existing.id
                } else {
                    repository.insertProduct(updated)
                }

                if (needsPriceRecord) {
                    repository.insertPriceRecord(
                        RegistroPrecio(productId = savedId, storeId = storeId, price = price)
                    )
                }
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SQLiteConstraintException) {
                // Defensa en capas: el chequeo de colisión debería haberlo atrapado antes,
                // pero con el índice único una colisión que se cuela revienta el guardado.
                // Sin esto, la app se cae.
                onError(UiMessage(R.string.error_product_barcode_foreign))
            } catch (e: Exception) {
                onError(UiMessage(R.string.error_product_save_failed))
            }
        }
    }

    suspend fun getProductById(id: Long) = repository.getProductById(id)
    fun getProductByIdFlow(id: Long): StateFlow<Producto?> = productsById.getOrPut(id) {
        repository.getProductByIdFlow(id)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = null
            )
    }
    suspend fun getStoreById(id: Long) = repository.getStoreById(id)

    fun deleteProduct(product: Producto) {
        viewModelScope.launch { repository.deleteProduct(product) }
    }

    fun deletePriceRecord(record: RegistroPrecio) {
        viewModelScope.launch { repository.deletePriceRecord(record) }
    }

    fun restorePriceRecord(record: RegistroPrecio) {
        viewModelScope.launch { repository.insertPriceRecord(record) }
    }
}
