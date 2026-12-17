package com.rodrip.precioslocales.comparador.data.local.model

import androidx.room.Embedded
import com.rodrip.precioslocales.comparador.data.local.entity.Producto

data class ProductWithPrice(
    @Embedded val product: Producto,
    val price: Double,
    val lastUpdate: Long
) {
    /** El precio es más viejo que el umbral de vigencia (#15). */
    val isStale: Boolean
        get() = PriceFreshness.isStale(lastUpdate)

    /** Días desde la última actualización del precio. */
    val ageInDays: Int
        get() = PriceFreshness.ageInDays(lastUpdate)

    /** Texto de la antigüedad del precio: "hace 45 días". */
    val ageLabel: String
        get() = PriceFreshness.ageLabel(lastUpdate)
}
