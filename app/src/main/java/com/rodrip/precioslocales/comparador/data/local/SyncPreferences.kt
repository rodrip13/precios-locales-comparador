package com.rodrip.precioslocales.comparador.data.local

import android.content.Context
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * La marca de sync: hasta cuándo se sincronizó el catálogo.
 *
 * Es una interface mínima a propósito: [SyncPreferences] la implementa con
 * DataStore y el `SyncManager` solo depende de esta, así se puede testear la
 * sync con un fake en vez de con DataStore.
 */
interface SyncWatermarkStore {
    /** Momento de la última sync completa (0 si nunca se sincronizó). */
    suspend fun getLastSyncedAtOnce(): Long

    /** Guarda el momento de la última sync completa. */
    suspend fun saveLastSyncedAt(timestamp: Long)
}

class SyncPreferences(private val context: Context) : SyncWatermarkStore {

    companion object {
        val LAST_SYNCED_AT_KEY = longPreferencesKey("last_synced_at")
        val CONTRIBUTOR_ID_KEY = stringPreferencesKey("contributor_id")
    }

    val lastSyncedAt: Flow<Long> = context.dataStore.data
        .map { it[LAST_SYNCED_AT_KEY] ?: 0L }

    val contributorId: Flow<String?> = context.dataStore.data
        .map { it[CONTRIBUTOR_ID_KEY] }

    override suspend fun saveLastSyncedAt(timestamp: Long) {
        context.dataStore.edit { it[LAST_SYNCED_AT_KEY] = timestamp }
    }

    suspend fun saveContributorId(uid: String) {
        context.dataStore.edit { it[CONTRIBUTOR_ID_KEY] = uid }
    }

    override suspend fun getLastSyncedAtOnce(): Long =
        context.dataStore.data.map { it[LAST_SYNCED_AT_KEY] ?: 0L }.first()
}


