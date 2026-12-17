package com.rodrip.precioslocales.comparador.data.local.model

/**
 * Vigencia de un precio (#15).
 *
 * Un precio más viejo que [MAX_AGE_DAYS] se considera **desactualizado**: se sigue mostrando
 * (el usuario quiere ver el último precio que se conoce de ese local) pero no lleva el badge
 * de "¡MEJOR PRECIO!" y la pantalla lo avisa.
 *
 * El umbral vive acá y en ningún otro lado: cambiarlo es cambiar esta constante.
 */
object PriceFreshness {

    /** Días de margen a partir de los cuales un precio se considera desactualizado. */
    const val MAX_AGE_DAYS = 30

    private const val MILLIS_PER_MINUTE = 60L * 1000
    private const val MILLIS_PER_HOUR = 60 * MILLIS_PER_MINUTE
    private const val MILLIS_PER_DAY = 24 * MILLIS_PER_HOUR

    /** Momento (en milisegundos) a partir del cual un precio se considera vigente. */
    fun freshSince(now: Long = System.currentTimeMillis()): Long =
        now - MAX_AGE_DAYS * MILLIS_PER_DAY

    /** ¿El precio es más viejo que el umbral? */
    fun isStale(timestamp: Long, now: Long = System.currentTimeMillis()): Boolean =
        timestamp < freshSince(now)

    /** Días transcurridos desde la última actualización (0 si es de hoy). */
    fun ageInDays(timestamp: Long, now: Long = System.currentTimeMillis()): Int =
        ((now - timestamp) / MILLIS_PER_DAY).toInt().coerceAtLeast(0)

    /** Texto corto de la antigüedad: "hace 20 min", "hace 3 h", "hace 45 días". */
    fun ageLabel(timestamp: Long, now: Long = System.currentTimeMillis()): String {
        val elapsed = (now - timestamp).coerceAtLeast(0)
        val minutes = elapsed / MILLIS_PER_MINUTE
        val hours = elapsed / MILLIS_PER_HOUR
        val days = elapsed / MILLIS_PER_DAY
        return when {
            minutes < 60 -> "hace $minutes min"
            hours < 24 -> "hace $hours h"
            else -> "hace $days días"
        }
    }
}
