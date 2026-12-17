package com.rodrip.precioslocales.comparador.data.local

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.rodrip.precioslocales.comparador.data.model.UruguayGeo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Persiste el conjunto de departamentos que el usuario quiere ver en su vista de locales.
 *
 * Un conjunto vacío ( = cadena vacía ) significa "mostrar todos los departamentos":
 * es el estado "todas", que la UI representa de forma explícita (ningún checkbox
 * tildado y la opción "Todas" marcada).
 */
class CityGroupPreferences(private val context: Context) {

    companion object {
        private val ACTIVE_DEPARTMENTS_KEY = stringPreferencesKey("active_departments")
        private const val SEPARATOR = "|"
    }

    /** Flow con el Set<String> de departamentos activos; vacío → todos activos. */
    val activeDepartmentsFlow: Flow<Set<String>> = context.dataStore.data
        .map { prefs -> readDepartments(prefs) }

    /** Suspending variant para usarla desde coroutines sin Flow. */
    suspend fun getActiveDepartmentsOnce(): Set<String> = activeDepartmentsFlow.first()

    /** Reemplaza todo el conjunto de departamentos activos. */
    suspend fun setActiveDepartments(departments: Set<String>) {
        context.dataStore.edit { prefs ->
            prefs[ACTIVE_DEPARTMENTS_KEY] = departments.joinToString(SEPARATOR)
        }
    }

    /**
     * Activa o desactiva un departamento individualmente.
     *
     * En el estado "todas" (conjunto vacío) tocar un departamento lo deja de
     * mostrar: se siguen mostrando todos los demás, nunca queda mostrando solo
     * ese. Con un filtro ya personalizado el toggle agrega o saca el
     * departamento del conjunto.
     */
    suspend fun toggleDepartment(dept: String) {
        context.dataStore.edit { prefs ->
            val current = readDepartments(prefs)
            val next = toggleDepartmentInFilter(current, dept, allDepartments())
            prefs[ACTIVE_DEPARTMENTS_KEY] = next.joinToString(SEPARATOR)
        }
    }

    /** Vuelve al estado "todas": se muestran todos los departamentos. */
    suspend fun clearDepartments() {
        context.dataStore.edit { prefs -> prefs[ACTIVE_DEPARTMENTS_KEY] = "" }
    }

    /** Todos los departamentos por los que se puede filtrar. */
    fun allDepartments(): Set<String> = UruguayGeo.getDepartmentNames().toSet()

    /** True cuando el conjunto está vacío (= mostrar todo). */
    fun isShowAll(active: Set<String>): Boolean = active.isEmpty()

    private fun readDepartments(prefs: Preferences): Set<String> =
        (prefs[ACTIVE_DEPARTMENTS_KEY] ?: "")
            .split(SEPARATOR)
            .filter { it.isNotEmpty() }
            .toSet()
}

/**
 * Aplica el toggle de un departamento sobre el conjunto de departamentos que
 * se muestran.
 *
 * - Estado "todas" (conjunto vacío): el departamento tocado deja de mostrarse,
 *   así que se muestran todos los demás. Nunca queda mostrando solo ese.
 * - Filtro personalizado: el departamento se agrega o se saca del conjunto.
 *   Si al sacarlo queda vacío, se vuelve al estado "todas".
 */
internal fun toggleDepartmentInFilter(
    current: Set<String>,
    dept: String,
    allDepartments: Set<String>
): Set<String> = when {
    current.isEmpty() -> allDepartments - dept
    dept in current -> current - dept
    else -> current + dept
}
