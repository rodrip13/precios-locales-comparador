package com.rodrip.precioslocales.comparador.ui

import androidx.annotation.StringRes

/**
 * Mensaje para mostrar en pantalla: el id del string de strings.xml y los
 * argumentos del formato.
 *
 * El ViewModel no conoce textos: devuelve el id y los datos, y la pantalla lo
 * traduce con stringResource. Así el mensaje puede depender de datos (el
 * barcode que colisiona, por ejemplo) sin volver a un literal en el código.
 */
data class UiMessage(@StringRes val resId: Int, val args: List<Any> = emptyList())
