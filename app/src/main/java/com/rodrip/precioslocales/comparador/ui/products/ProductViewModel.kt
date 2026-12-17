package com.rodrip.precioslocales.comparador.ui.products

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.local.model.ProductWithPrice
import com.rodrip.precioslocales.comparador.data.local.model.StoreWithPrice
import com.rodrip.precioslocales.comparador.data.repository.MainRepository
import com.rodrip.precioslocales.comparador.data.repository.ProductLookupResult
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Tolerancia para comparar precios: evita duplicar filas por ruido de coma flotante. */
private const val PRICE_EPSILON = 0.001

/** Origen del producto encontrado al escanear un barcode */
enum class ProductSource { LOCAL, REMOTE, NOT_FOUND }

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

    fun getProductsWithPricesByStore(storeId: Long): StateFlow<List<ProductWithPrice>> = 
        repository.getProductsWithPricesByStore(storeId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    fun getStoresWithPricesForProduct(productId: Long): StateFlow<List<StoreWithPrice>> =
        repository.getStoresWithPricesForProduct(productId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // initialValue = null → distinguishes "loading" from "truly empty" (emptyList).
    // This prevents the false empty-state flash while Room emits the first result.
    fun getPriceHistory(productId: Long, storeId: Long): StateFlow<List<RegistroPrecio>?> =
        repository.getPriceHistoryForProductAtStore(productId, storeId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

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
    val nameSuggestions: StateFlow<List<Producto>> = _nameQuery
        .debounce(300L)
        .filter { it.length >= 4 }
        .flatMapLatest { query -> repository.searchProductsByName(query) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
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
        onError: (String) -> Unit = {},
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            // ── 1. Validaciones ────────────────────────────────────────────
            if (name.isBlank()) {
                onError("El nombre del producto es obligatorio")
                return@launch
            }
            if (price <= 0.0) {
                onError("El precio debe ser mayor a 0")
                return@launch
            }
            if (storeId <= 0L) {
                onError("Elegí el local comercial")
                return@launch
            }

            // ── 2. Barcode ──────────────────────────────────────────────────
            // PUNTO DE ENGANCHE WS-4 (issue #8): chequeo de colisión de barcode.
            // Si el barcode ya pertenece a otro producto, reportá con onError(...)
            // y hacé return@launch sin guardar nada.

            // ── 3. Armado del producto ─────────────────────────────────────
            // Se parte siempre del producto existente: reconstruir la entidad
            // desde cero pierde remoteId, remotePhotoUrl y createdAt.
            val existing = when {
                productId != 0L -> repository.getProductById(productId)
                !barcode.isNullOrBlank() -> repository.getProductByBarcode(barcode)
                else -> null
            }

            val updated = existing?.copy(
                barcode = barcode ?: existing.barcode,
                name = name,
                weightQuantity = weightQuantity,
                photoUri = photoUri ?: existing.photoUri,
                remoteId = remoteId ?: existing.remoteId,
                remotePhotoUrl = remotePhotoUrl ?: existing.remotePhotoUrl
            ) ?: Producto(
                barcode = barcode,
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
        }
    }

    suspend fun getProductById(id: Long) = repository.getProductById(id)
    fun getProductByIdFlow(id: Long): StateFlow<Producto?> = repository.getProductByIdFlow(id)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )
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
