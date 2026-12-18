package com.rodrip.precioslocales.comparador.data.local

import android.content.Context
import android.database.Cursor
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.driver.SupportSQLiteConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Esqueleto base para los tests de migración de Room.
 *
 * Deja resuelto de una sola vez todo el plumbing de los tests de migración:
 *  - [MigrationTestHelper] con los schemas exportados por Room (app/schemas se
 *    expone como assets del source set `debug`, ver app/build.gradle.kts).
 *  - Creación de la base en la versión de partida a partir del JSON exportado.
 *  - Corrida de las migraciones y validación del schema resultante contra el
 *    JSON de destino (la validación la hace Room, no este helper).
 *
 * Desde Room 2.7 el helper se construye con un [androidx.sqlite.SQLiteDriver]
 * en vez de con un [androidx.sqlite.db.SupportSQLiteOpenHelper.Factory]: el
 * constructor viejo `(instrumentation, databaseClass)` quedó deprecado y su
 * implementación rompe en Windows, porque `SupportSQLiteDriver.open()` compara
 * el nombre configurado con la ruta pedida cortando por el último `/` y en
 * Windows las rutas usan `\`. Con [AndroidSQLiteDriver] no hay esa comparación:
 * abre la ruta que se le pase, sin más.
 *
 * El driver [AndroidSQLiteDriver] devuelve conexiones [SupportSQLiteConnection],
 * que exponen la [SupportSQLiteDatabase] de abajo. Por eso los tests siguen
 * trabajando con la API clásica (`execSQL`, `query`, `close`) sin cambios.
 *
 * Uso — ejemplo del WS-1 para la migración 3->4:
 *
 * ```
 * class Migration3To4Test : RoomMigrationTestCase() {
 *
 *     @Test
 *     fun migra_3_a_4_conservando_los_registros_de_precios() {
 *         val db = createDatabase(3)
 *         db.execSQL("INSERT INTO stores (...) VALUES (...)")
 *         db.execSQL("INSERT INTO products (...) VALUES (...)")
 *         db.execSQL("INSERT INTO price_records (...) VALUES (...)")
 *         db.close()
 *
 *         migrateAndValidate(4, AppDatabase.MIGRATION_3_4)
 *
 *         // la migración no puede perder filas ni cambiar ids
 *         val precios = queryMigrated(
 *             "SELECT id, productId, storeId, price FROM price_records"
 *         )
 *         assertEquals(1, precios.size)
 *         assertEquals(listOf(1L, 1L, 1L, 25.5), precios[0])
 *     }
 * }
 * ```
 *
 * @see RoomMigrationTestCaseTest para un test que usa el esqueleto de punta a punta.
 */
@RunWith(RobolectricTestRunner::class)
abstract class RoomMigrationTestCase {

    @get:Rule
    val migrationHelper: MigrationTestHelper = MigrationTestHelper(
        instrumentation = InstrumentationRegistry.getInstrumentation(),
        file = databaseFile,
        driver = AndroidSQLiteDriver(),
        databaseClass = AppDatabase::class
    )

    protected val context: Context
        get() = ApplicationProvider.getApplicationContext()

    /**
     * Archivo SQLite donde vive la base del test.
     *
     * Es el mismo path que usaba el helper por su cuenta antes (`getDatabasePath`
     * del target context), así que no hay que inventar rutas: el helper abre
     * este archivo y el resto del esqueleto lo lee y escribe.
     */
    private val databaseFile: File
        get() = context.getDatabasePath(TEST_DATABASE_NAME)

    /** Base ya migrada: la que devolvió el helper en la última migración. */
    private var migratedDatabase: SupportSQLiteDatabase? = null

    /**
     * Crea la base en la versión [version] usando el schema exportado por Room
     * y la devuelve abierta para poder sembrar datos.
     *
     * Borra el archivo antes de crearlo: a diferencia del helper de Room 2.6,
     * el de 2.8 no lo borra y falla si la base ya existe.
     */
    protected fun createDatabase(version: Int): SupportSQLiteDatabase {
        deleteDatabaseFile()
        return migrationHelper.createDatabase(version).asSupportSQLiteDatabase()
    }

    /**
     * Corre [migrations] sobre la base creada y valida el schema resultante
     * contra el JSON exportado de la versión [targetVersion].
     *
     * Falla si la migración deja columnas, índices o claves foráneas distintas
     * de las del schema exportado, o si deja tablas que no están en ese schema.
     */
    protected fun migrateAndValidate(targetVersion: Int, vararg migrations: Migration) {
        val db = migrationHelper
            .runMigrationsAndValidate(targetVersion, migrations.toList())
            .asSupportSQLiteDatabase()
        validateNoExtraTables(db, targetVersion)
        migratedDatabase = db
    }

    /** Abre la base ya migrada para poder consultarla. */
    protected fun openMigratedDatabase(): SupportSQLiteDatabase {
        val db = requireNotNull(migratedDatabase) {
            "la base todavia no se migro: llamá a migrateAndValidate() primero"
        }
        return db
    }

    /**
     * Corre [sql] contra la base migrada y devuelve las filas.
     *
     * Cada fila es una lista con los valores de la consulta, en el orden de las
     * columnas: `null` para NULL, [Long] para enteros, [Double] para reales y
     * [String] para el resto.
     */
    protected fun queryMigrated(sql: String): List<List<Any?>> {
        val db = openMigratedDatabase()
        return queryRows(db, sql)
    }

    /**
     * Corre [sql] contra cualquier base abierta y devuelve las filas.
     *
     * Sirve para leer las filas ANTES de la migración (con la
     * [SupportSQLiteDatabase] que devuelve [createDatabase]) y DESPUÉS (con la
     * de [openMigratedDatabase]), de forma comparable, para poder afirmar que la
     * migración conservó las mismas filas con los mismos ids.
     */
    protected fun queryRows(db: SupportSQLiteDatabase, sql: String): List<List<Any?>> =
        db.query(sql).use { cursor ->
            val rows = mutableListOf<List<Any?>>()
            while (cursor.moveToNext()) {
                rows.add((0 until cursor.columnCount).map { readValue(cursor, it) })
            }
            rows
        }

    private fun readValue(cursor: Cursor, column: Int): Any? = when (cursor.getType(column)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(column)
        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(column)
        else -> cursor.getString(column)
    }

    /**
     * Falla si la base migrada tiene tablas que no están en el schema exportado
     * de [targetVersion].
     *
     * El helper de Room 2.8 ya no valida esto (su `runMigrationsAndValidate` no
     * tiene el flag `validateDroppedTables` del constructor viejo), así que se
     * hace acá para no perder la verificación: una migración que deja una tabla
     * colgada tiene que fallar el test.
     */
    private fun validateNoExtraTables(db: SupportSQLiteDatabase, targetVersion: Int) {
        val expected = schemaTables(targetVersion)
        val actual = queryRows(db, "SELECT name FROM sqlite_master WHERE type = 'table'")
            .map { it[0] as String }
        val extra = actual.filter { it !in expected && it !in ROOM_INTERNAL_TABLES }
        check(extra.isEmpty()) {
            "la base migrada a la version $targetVersion tiene tablas que no estan " +
                "en el schema exportado: $extra"
        }
    }

    /**
     * Tablas que declara el schema exportado de [version]: las de las entities
     * y las de las views.
     */
    private fun schemaTables(version: Int): Set<String> {
        val text = context.assets
            .open("$SCHEMA_ASSET_FOLDER/$version.json")
            .bufferedReader()
            .use { it.readText() }
        val database = JSONObject(text).getJSONObject("database")
        val tables = mutableSetOf<String>()
        database.optJSONArray("entities")?.let { entities ->
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                tables.add(entity.getString("tableName"))
                // Las tablas sombra de FTS (FTS4/FTS5) cuelgan del nombre de la
                // entity con sufijo "_content", "_segments", "_docsize", etc.
                if (entity.has("ftsVersion")) {
                    tables.addAll(ftsShadowTables(entity.getString("tableName")))
                }
            }
        }
        database.optJSONArray("views")?.let { views ->
            for (i in 0 until views.length()) {
                tables.add(views.getJSONObject(i).getString("viewName"))
            }
        }
        return tables
    }

    private fun ftsShadowTables(tableName: String): List<String> =
        listOf("content", "segments", "docsize", "stat", "config", "data", "idx")
            .map { "${tableName}_$it" }

    /** Borra el archivo de la base (y sus journals) para empezar de cero. */
    private fun deleteDatabaseFile() {
        val file = databaseFile
        if (file.exists()) {
            check(file.delete()) { "no se pudo borrar la base previa: ${file.path}" }
        }
        listOf(File("${file.path}-wal"), File("${file.path}-shm"), File("${file.path}-journal"))
            .forEach { if (it.exists()) it.delete() }
    }

    /**
     * Room 2.8 devuelve [SQLiteConnection]; los tests usan la API de
     * [SupportSQLiteDatabase], que viene adentro de la [SupportSQLiteConnection]
     * que abre [AndroidSQLiteDriver].
     */
    private fun SQLiteConnection.asSupportSQLiteDatabase(): SupportSQLiteDatabase {
        check(this is SupportSQLiteConnection) {
            "se esperaba una SupportSQLiteConnection y se obtuvo ${this::class}"
        }
        return db
    }

    companion object {
        const val TEST_DATABASE_NAME = "migration-test.db"

        /** Carpeta de assets donde Room exporta los schemas (nombre de la clase). */
        private val SCHEMA_ASSET_FOLDER: String = requireNotNull(AppDatabase::class.qualifiedName)

        /** Tablas que crea Room y que no están en el schema exportado. */
        private val ROOM_INTERNAL_TABLES = setOf(
            "room_master_table",
            "sqlite_sequence",
            "android_metadata"
        )
    }
}
