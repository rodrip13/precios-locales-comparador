package com.rodrip.precioslocales.comparador.data.remote

import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.IOException

/**
 * Se lanza cuando una consulta remota falla por conectividad: no hay red,
 * la red se cayó o venció el tiempo de espera.
 *
 * Contrato con el resto de la app:
 *  - `null` (en `fetchByBarcode`) y `emptyList()` (en `fetchByName`) significan
 *    "la consulta funcionó y no encontró nada". Eso NO es un error.
 *  - Un fallo de red se lanza como [RemoteUnavailableException], para que la
 *    UI pueda distinguir "no hay conexión" de "no existe".
 *  - Cualquier otro error (permisos, consulta inválida, etc.) se propaga tal
 *    cual, sin envolver.
 */
class RemoteUnavailableException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {

    companion object {
        /**
         * Código de error de Firebase Auth cuando el fallo es de red.
         */
        const val ERROR_NETWORK_REQUEST_FAILED = "ERROR_NETWORK_REQUEST_FAILED"

        /**
         * `true` si el error es de conectividad y no un fallo de la consulta.
         */
        fun isConnectivityFailure(error: Throwable): Boolean = when (error) {
            is FirebaseFirestoreException -> error.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                    error.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
            // El sign-in anónimo también falla por red: sin sesión no hay
            // permisos de lectura ni de escritura.
            is FirebaseAuthException -> error.errorCode == ERROR_NETWORK_REQUEST_FAILED
            is IOException -> true
            else -> false
        }
    }
}
