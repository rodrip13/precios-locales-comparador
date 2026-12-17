package com.rodrip.precioslocales.comparador.data.util

import java.text.Normalizer
import java.util.Locale

/** Marcas diacriticas combinantes (los acentos) que deja [Normalizer.Form.NFD]. */
private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")

/** Renglones de espacios (o tabuladores) seguidos. */
private val WHITESPACE_RUN = Regex("\\s+")

/**
 * Normaliza texto para poder compararlo: recorta los espacios de los extremos,
 * colapsa los espacios internos, pasa a minusculas (independiente del locale
 * del dispositivo) y elimina los acentos.
 *
 * Es la unica normalizacion del proyecto, para que no este duplicada en dos
 * lados: la usa la busqueda (que tiene que encontrar "limon" cuando el
 * producto se llama "Limon") y la comparte el export CSV.
 *
 * Ojo: al quitar los acentos la "n" con tilde queda como "n" ("manana"
 * queda "manana"), que es el comportamiento habitual de la normalizacion.
 */
fun normalizeText(value: String?): String {
    if (value.isNullOrEmpty()) return ""
    val withoutMarks = COMBINING_MARKS.replace(
        Normalizer.normalize(value, Normalizer.Form.NFD),
        ""
    )
    return withoutMarks.trim().replace(WHITESPACE_RUN, " ").lowercase(Locale.ROOT)
}

/**
 * True cuando el texto es ASCII puro. En ese caso el `LIKE` de SQLite ya
 * ignora mayusculas, asi que se puede usar como camino rapido en SQL; si hay
 * acentos o cualquier caracter no ASCII hay que filtrar en memoria.
 */
fun isAsciiOnly(value: String?): Boolean = value != null && value.all { it.code in 0..127 }

/**
 * True cuando [text] contiene [query] ignorando mayusculas y acentos.
 */
fun containsNormalized(text: String?, query: String?): Boolean {
    val needle = normalizeText(query)
    if (needle.isEmpty()) return false
    return normalizeText(text).contains(needle)
}

/**
 * True cuando un producto coincide con la query de busqueda: por codigo de
 * barras (exacto, sin espacios: es como se guardan) o por nombre, ignorando
 * mayusculas y acentos.
 */
fun matchesQuery(name: String?, barcode: String?, query: String?): Boolean {
    val q = query?.trim() ?: return false
    if (q.isEmpty()) return false
    if (!barcode.isNullOrEmpty() && barcode == q) return true
    return containsNormalized(name, q)
}
