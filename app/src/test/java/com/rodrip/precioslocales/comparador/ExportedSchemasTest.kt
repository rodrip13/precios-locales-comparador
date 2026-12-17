package com.rodrip.precioslocales.comparador

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.rodrip.precioslocales.comparador.data.local.AppDatabase
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/**
 * Verifica que los schemas exportados por Room estén versionados y al día.
 *
 * El `identityHash` es la firma del schema que Room calcula a partir del
 * código. Si se cambia una entity y no se vuelve a exportar el schema, el hash
 * de la base deja de coincidir con el del JSON versionado y este test falla.
 */
@RunWith(RobolectricTestRunner::class)
class ExportedSchemasTest {

    @Test
    fun hay_un_schema_exportado_por_cada_version_sin_saltos() {
        val versions = readSchemas().keys.sorted()

        assertTrue("no hay ningun schema exportado", versions.isNotEmpty())
        assertEquals(
            "faltan schemas entre las versiones exportadas",
            (1..versions.last()).toList(),
            versions
        )
    }

    @Test
    fun el_schema_exportado_corresponde_al_codigo_actual() {
        val schemas = readSchemas()
        val current = schemas.getValue(schemas.keys.max())

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val liveHash = db.query(
                SimpleSQLiteQuery("SELECT identity_hash FROM room_master_table WHERE id = 42")
            ).use { cursor ->
                assertTrue("room_master_table vacio", cursor.moveToFirst())
                cursor.getString(0)
            }

            assertEquals(
                "el schema exportado no corresponde al codigo actual: " +
                    "regeneralo con :app:kspDebugKotlin",
                current.getString("identityHash"),
                liveHash
            )
        } finally {
            db.close()
        }
    }

    private fun readSchemas(): Map<Int, JSONObject> {
        val schemas = mutableMapOf<Int, JSONObject>()
        var version = 1
        while (true) {
            val path = "$SCHEMA_PATH/$version.json"
            val text = try {
                context.assets.open(path).bufferedReader().use { it.readText() }
            } catch (e: IOException) {
                break
            }
            val schema = JSONObject(text).getJSONObject("database")
            assertEquals(
                "el schema $version.json declara otra version",
                version,
                schema.getInt("version")
            )
            schemas[version] = schema
            version++
        }
        return schemas
    }

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private companion object {
        const val SCHEMA_PATH = "com.rodrip.precioslocales.comparador.data.local.AppDatabase"
    }
}
