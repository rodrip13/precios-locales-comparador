package com.rodrip.precioslocales.comparador.data.local.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tests del escape CSV (WS-5, issue #12).
 * Kotlin puro: no dependen de Room ni de la instrumentacion.
 */
class CsvExportRowTest {

    private val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

    @Test
    fun escapaComasYComillas() {
        assertEquals(
            "\"Leche, 1L \"\"especial\"\"\"",
            escapeCsvField("Leche, 1L \"especial\"")
        )
    }

    @Test
    fun escapaSaltosDeLinea() {
        assertEquals("\"linea1\nlinea2\"", escapeCsvField("linea1\nlinea2"))
        assertEquals("\"linea1\r\nlinea2\"", escapeCsvField("linea1\r\nlinea2"))
    }

    @Test
    fun noEnvuelveCamposSinRiesgo() {
        assertEquals("Leche 1L", escapeCsvField("Leche 1L"))
        assertEquals("", escapeCsvField(null))
    }

    @Test
    fun lineaCsvEscapaCadaCampo() {
        val row = CsvExportRow(
            productName = "Leche, 1L \"especial\"",
            barcode = "123456",
            weightQuantity = "1 L",
            storeName = "Almac\u00E9n \"El Le\u00F3n\"",
            storeAddress = "Av. Italia 1234, apto 5",
            price = 89.9,
            timestamp = 0L
        )

        assertEquals(
            listOf(
                "\"Leche, 1L \"\"especial\"\"\"",
                "123456",
                "1 L",
                "\"Almac\u00E9n \"\"El Le\u00F3n\"\"\"",
                "\"Av. Italia 1234, apto 5\"",
                "89.9",
                dateFormat.format(Date(0))
            ).joinToString(","),
            row.toCsvLine(dateFormat)
        )
    }

    @Test
    fun barcodeNuloSaleVacio() {
        val row = CsvExportRow(
            productName = "Leche",
            barcode = null,
            weightQuantity = "1 L",
            storeName = "Almacen",
            storeAddress = "Av. Italia 1234",
            price = 89.9,
            timestamp = 0L
        )

        assertEquals("Leche,,1 L,Almacen,Av. Italia 1234,89.9,", row.toCsvLine(dateFormat).removeSuffix(dateFormat.format(Date(0))))
    }

    @Test
    fun exportaElTextoOriginalConAcentosYElPrecioConPunto() {
        val original = Locale.getDefault()
        try {
            // Locale con coma decimal: el precio tiene que salir igual, con punto.
            Locale.setDefault(Locale.GERMANY)

            val row = CsvExportRow(
                productName = "Limón en lata",
                barcode = "123456",
                weightQuantity = "1 L",
                storeName = "Almacén El León",
                storeAddress = "Av. Italia 1234",
                price = 89.9,
                timestamp = 0L
            )

            val line = row.toCsvLine(SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()))

            // El texto sale tal cual lo tenía el usuario: sin normalizar,
            // sin quitar acentos.
            assertTrue(line.contains("Limón en lata"))
            assertTrue(line.contains("Almacén El León"))
            // El precio siempre con punto decimal, sea cual sea el locale.
            assertTrue(line.contains(",89.9,"))
        } finally {
            Locale.setDefault(original)
        }
    }
}
