package com.rodrip.precioslocales.comparador.data.local.model

import java.text.SimpleDateFormat
import java.util.Date

/**
 * Encabezado del CSV de exportacion. Igual al que arma hoy la app: se deja
 * asi para no cambiar el archivo que ya conoce el usuario.
 */
const val CSV_EXPORT_HEADER = "Producto,CódigoBarras,PesoCantidad,Local,Direccion,Precio,FechaRegistro"

/**
 * Escapa un valor para escribirlo en un CSV.
 *
 * Duplica las comillas dobles y envuelve el campo entre comillas cuando
 * contiene coma, comilla o salto de linea. Sin esto, un producto llamado
 * `Leche, 1L "especial"` rompe las columnas del archivo.
 */
fun escapeCsvField(value: String?): String {
    val raw = value ?: return ""
    val needsQuotes = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    val escaped = raw.replace("\"", "\"\"")
    return if (needsQuotes) "\"$escaped\"" else escaped
}

data class CsvExportRow(
    val productName: String,
    val barcode: String?,
    val weightQuantity: String,
    val storeName: String,
    val storeAddress: String,
    val price: Double,
    val timestamp: Long
) {
    /**
     * Serializa la fila como una linea CSV (sin el salto de linea final).
     * Cada campo de texto va escapado con [escapeCsvField].
     */
    fun toCsvLine(dateFormat: SimpleDateFormat): String = listOf(
        escapeCsvField(productName),
        escapeCsvField(barcode),
        escapeCsvField(weightQuantity),
        escapeCsvField(storeName),
        escapeCsvField(storeAddress),
        price.toString(),
        dateFormat.format(Date(timestamp))
    ).joinToString(",")
}
