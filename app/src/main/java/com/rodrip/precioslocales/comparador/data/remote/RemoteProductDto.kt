package com.rodrip.precioslocales.comparador.data.remote

/**
 * Representación de un producto en Firestore.
 * NO incluye precio ni local comercial — esos datos son estrictamente locales.
 */
data class RemoteProductDto(
    val remoteId: String = "",
    val barcode: String = "",
    val name: String = "",
    val weightQuantity: String = "",
    val photoUrl: String? = null,
    val updatedAt: Long = 0L,
    val uploadedBy: String = "",   // UID anónimo del contribuidor
    /**
     * `true` si el `updatedAt` del documento lo puso el servidor (un
     * `Timestamp` de Firestore) y `false` si es el número que escribían las
     * versiones viejas de la app con el reloj del dispositivo.
     *
     * La marca de sync solo puede avanzar con fechas de servidor: un número
     * viejo con el reloj desfasado hacia el futuro la envenenaría y el pull
     * dejaría de traer todo lo nuevo.
     */
    val updatedAtFromServer: Boolean = false
)

