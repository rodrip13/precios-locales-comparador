package com.rodrip.precioslocales.comparador

import android.app.Application

/**
 * Application mínima para los tests unitarios (Robolectric).
 *
 * La app real ([MainApplication]) inicializa Cloudinary y Firebase en
 * `onCreate`. Robolectric crea la Application en cada test y esas
 * inicializaciones no son idempotentes: `MediaManager.init` tira
 * "MediaManager is already initialized" en el segundo test del mismo sandbox.
 *
 * Los tests usan esta Application en vez de la real (ver
 * `app/src/test/resources/robolectric.properties`).
 */
class TestApplication : Application()
