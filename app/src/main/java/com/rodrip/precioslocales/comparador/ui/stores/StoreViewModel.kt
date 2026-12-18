package com.rodrip.precioslocales.comparador.ui.stores

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.model.UruguayGeo
import com.rodrip.precioslocales.comparador.data.repository.MainRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// ─── Estado de la verificación anti-duplicados ────────────────────────────────

sealed class StoreCheckState {
    object Idle : StoreCheckState()
    object Checking : StoreCheckState()
    data class Clear(val pendingStore: LocalComercial) : StoreCheckState()
    data class LocalDuplicate(
        val existing: LocalComercial,
        val pendingStore: LocalComercial,
        val distanceMeters: Double
    ) : StoreCheckState()
    object Saved : StoreCheckState()
}

class StoreViewModel(private val repository: MainRepository) : ViewModel() {

    private val _userLocation = MutableStateFlow<Pair<Double, Double>?>(null)
    val userLocation: StateFlow<Pair<Double, Double>?> = _userLocation.asStateFlow()

    private val _sortByDistance = MutableStateFlow(false)
    val sortByDistance: StateFlow<Boolean> = _sortByDistance.asStateFlow()

    val activeDepartments: StateFlow<Set<String>> = repository.getActiveDepartmentsFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val stores: StateFlow<List<LocalComercial>> = combine(
        repository.getAllStores(),
        activeDepartments,
        _userLocation,
        _sortByDistance
    ) { allStores, activeDepts, location, sort ->
        val filtered = if (activeDepts.isEmpty()) allStores
        else allStores.filter { it.department in activeDepts }
        if (sort && location != null)
            filtered.sortedBy { UruguayGeo.haversineMeters(location.first, location.second, it.latitude, it.longitude) }
        else filtered
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _checkState = MutableStateFlow<StoreCheckState>(StoreCheckState.Idle)
    val checkState: StateFlow<StoreCheckState> = _checkState.asStateFlow()

    fun checkBeforeSave(
        id: Long = 0L,
        name: String, address: String, hours: String,
        department: String, localidad: String,
        latitude: Double, longitude: Double
    ) {
        viewModelScope.launch {
            _checkState.value = StoreCheckState.Checking
            val pendingStore = LocalComercial(
                id = id, name = name.trim(), address = address.trim(),
                hours = hours.trim(), department = department, localidad = localidad.trim(),
                latitude = latitude, longitude = longitude
            )
            // Al editar, omitir la validación duplicados
            if (id != 0L) {
                _checkState.value = StoreCheckState.Clear(pendingStore); return@launch
            }
            // El chequeo de duplicados es SOLO local: los locales no se buscan en
            // la nube (issue #1).
            val delta = 0.001
            if (latitude != 0.0 || longitude != 0.0) {
                val locals = repository.findNearbyStoresByName(
                    name, latitude - delta, latitude + delta, longitude - delta, longitude + delta, excludeId = id
                )
                if (locals.isNotEmpty()) {
                    val dup = locals.first()
                    _checkState.value = StoreCheckState.LocalDuplicate(
                        dup, pendingStore,
                        UruguayGeo.haversineMeters(latitude, longitude, dup.latitude, dup.longitude)
                    ); return@launch
                }
            }
            _checkState.value = StoreCheckState.Clear(pendingStore)
        }
    }

    fun confirmSave(store: LocalComercial, onSuccess: () -> Unit) {
        viewModelScope.launch {
            if (store.id == 0L) repository.insertStore(store) else repository.updateStore(store)
            _checkState.value = StoreCheckState.Saved
            onSuccess()
        }
    }

    fun resetCheckState() { _checkState.value = StoreCheckState.Idle }

    fun setUserLocation(lat: Double, lon: Double) {
        _userLocation.value = Pair(lat, lon); _sortByDistance.value = true
    }

    fun clearDistanceSort() {
        _userLocation.value = null; _sortByDistance.value = false
    }

    fun toggleDepartment(dept: String) {
        viewModelScope.launch { repository.toggleDepartment(dept) }
    }

    /** Vuelve al filtro de zonas "todas": se muestran todos los departamentos. */
    fun showAllDepartments() {
        viewModelScope.launch { repository.showAllDepartments() }
    }

    suspend fun getStoreById(id: Long): LocalComercial? = repository.getStoreById(id)
    fun searchStores(query: String): Flow<List<LocalComercial>> = repository.searchStores(query)
    fun deleteStore(store: LocalComercial) { viewModelScope.launch { repository.deleteStore(store) } }

    /**
     * Registros de precio del local (NO productos).
     *
     * Al borrar un local, el CASCADE de `price_records.storeId -> stores.id` se lleva
     * TODOS sus registros de precio: el diálogo de confirmación tiene que decir
     * cuántos registros mueren, no cuántos productos tienen precio (#7). Un local
     * puede tener 3 productos con 5 registros de precio en total.
     *
     * La cuenta sale de la API pública del repositorio (los productos con precio del
     * local y el historial de cada uno). El DAO ya tiene la consulta de una sola vez
     * (`RegistroPrecioDao.countPriceRecordsForStore`): cuando el repositorio la
     * exponga, esta función puede delegar en ella (mismo número, una sola consulta).
     *
     * null mientras el conteo todavía no está: el botón de confirmar queda
     * deshabilitado hasta que llega el número.
     */
    fun getPriceRecordCountForStore(storeId: Long): StateFlow<Int?> =
        repository.getProductsWithPricesByStore(storeId)
            .map { productos ->
                // Solo los productos con precio en el local aportan registros: cada uno
                // aporta sus registros de precio en ese local.
                var total = 0
                for (producto in productos) {
                    total += repository
                        .getPriceHistoryForProductAtStore(producto.product.id, storeId)
                        .first()
                        .size
                }
                total
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
}