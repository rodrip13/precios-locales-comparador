package com.rodrip.precioslocales.comparador.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests de la normalizacion compartida (WS-5, issue #12).
 * Kotlin puro: no dependen de Room ni de la instrumentacion.
 */
class TextNormalizationTest {

    @Test
    fun normalizaAcentosYMayusculas() {
        assertEquals("limon", normalizeText("Lim\u00F3n"))
        assertEquals("leche entera", normalizeText("  Leche  Entera  "))
    }

    @Test
    fun normalizaLaEnyeComoN() {
        // Comportamiento esperado de la normalizacion por diacriticos.
        assertEquals("manana", normalizeText("Ma\u00F1ana"))
    }

    @Test
    fun nuloOVacioDevuelveCadenaVacia() {
        assertEquals("", normalizeText(null))
        assertEquals("", normalizeText(""))
        assertEquals("", normalizeText("   "))
    }

    @Test
    fun detectaTextoAsciiPuro() {
        assertTrue(isAsciiOnly("Leche 1L"))
        assertTrue(isAsciiOnly(""))
        assertFalse(isAsciiOnly("Lim\u00F3n"))
        assertFalse(isAsciiOnly(null))
    }

    @Test
    fun comparaIgnorandoAcentosYMausculas() {
        assertTrue(containsNormalized("Lim\u00F3n Tawny 500ml", "limon"))
        assertTrue(containsNormalized("Lim\u00F3n Tawny 500ml", "LIM\u00D3N"))
        assertTrue(containsNormalized("Leche Entera 1L", "leche"))
        assertFalse(containsNormalized("Lim\u00F3n Tawny 500ml", "naranja"))
    }

    @Test
    fun queryVaciaNoMatcheaNada() {
        assertFalse(containsNormalized("Leche", ""))
        assertFalse(containsNormalized("Leche", null))
    }

    @Test
    fun matcheaPorCodigoDeBarrasExacto() {
        assertTrue(matchesQuery("Leche Entera 1L", "7790123456789", "7790123456789"))
        assertTrue(matchesQuery("Leche Entera 1L", "7790123456789", " 7790123456789 "))
        assertFalse(matchesQuery("Leche Entera 1L", "7790123456789", "77901234567"))
    }

    @Test
    fun matcheaPorNombreIgnorandoAcentosYMausculas() {
        assertTrue(matchesQuery("Limón en lata", "", "limon"))
        assertTrue(matchesQuery("Limón en lata", null, "LIMÓN"))
        assertTrue(matchesQuery("Limón en lata", null, "en lata"))
        assertFalse(matchesQuery("Limón en lata", null, "naranja"))
    }
}
