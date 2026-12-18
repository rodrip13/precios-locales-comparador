package com.rodrip.precioslocales.comparador.ui.products

import com.rodrip.precioslocales.comparador.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Normalización y validación del precio escrito por el usuario (issue #5).
 *
 * Convención: la coma es el separador decimal (es lo que pone el teclado en
 * es-UY) y el punto es de miles, salvo que le sigan menos de 3 dígitos.
 */
class PriceInputTest {

    @Test
    fun `coma decimal`() {
        assertEquals(1.5, parsePriceInput("1,50")!!, 0.0001)
    }

    @Test
    fun `punto decimal`() {
        assertEquals(1500.5, parsePriceInput("1500.50")!!, 0.0001)
    }

    @Test
    fun `miles y decimal`() {
        assertEquals(1500.5, parsePriceInput("1.500,50")!!, 0.0001)
    }

    @Test
    fun `miles con punto`() {
        assertEquals(1500.0, parsePriceInput("1.500")!!, 0.0001)
    }

    @Test
    fun `miles con coma`() {
        assertEquals(1500.0, parsePriceInput("1,500,00")!!, 0.0001)
    }

    @Test
    fun `miles con punto y decimal`() {
        assertEquals(1500.0, parsePriceInput("1.500,00")!!, 0.0001)
    }

    @Test
    fun `espacios y simbolos`() {
        assertEquals(1500.5, parsePriceInput(" \$ 1.500,50 ")!!, 0.0001)
    }

    @Test
    fun `texto invalido devuelve null`() {
        assertNull(parsePriceInput(""))
        assertNull(parsePriceInput("   "))
        assertNull(parsePriceInput("abc"))
        assertNull(parsePriceInput("-5"))
    }

    @Test
    fun `el precio tiene que ser mayor a cero`() {
        assertEquals(R.string.error_price_not_positive, validatePriceInput("0"))
        assertEquals(R.string.error_price_not_positive, validatePriceInput("0,00"))
        assertNull(validatePriceInput("1,50"))
    }
}
