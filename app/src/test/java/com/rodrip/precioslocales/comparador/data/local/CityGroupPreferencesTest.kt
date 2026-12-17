package com.rodrip.precioslocales.comparador.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests de la lógica del filtro de zonas (WS-5, issue #12).
 * Kotlin puro: no dependen de DataStore ni de la instrumentación.
 */
class CityGroupPreferencesTest {

    private val all = setOf("Canelones", "Montevideo", "Rocha")

    @Test
    fun enEstadoTodasTocarUnDepartamentoNoDejaElFiltroMostrandoSoloEse() {
        // Estado "todas": el conjunto vacío muestra todos los departamentos.
        // Tocar uno no puede terminar mostrando únicamente ese.
        val result = toggleDepartmentInFilter(emptySet(), "Montevideo", all)

        assertEquals(setOf("Canelones", "Rocha"), result)
        assertTrue("Montevideo" !in result)
        assertTrue(result.size > 1)
    }

    @Test
    fun conFiltroPropioElToggleAgregaYSaca() {
        val inicial = setOf("Canelones", "Rocha")

        val agregado = toggleDepartmentInFilter(inicial, "Montevideo", all)
        assertEquals(setOf("Canelones", "Rocha", "Montevideo"), agregado)

        val quitado = toggleDepartmentInFilter(agregado, "Rocha", all)
        assertEquals(setOf("Canelones", "Montevideo"), quitado)
    }

    @Test
    fun sacarElUltimoDepartamentoVuelveAlEstadoTodas() {
        val soloUno = setOf("Montevideo")

        assertEquals(emptySet<String>(), toggleDepartmentInFilter(soloUno, "Montevideo", all))
    }
}
