package com.rodrip.precioslocales.comparador.data.local

import android.content.Context
import android.database.Cursor
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Esqueleto base para los tests de migración de Room.
 *
 * Deja resuelto de una sola vez todo el plumbing de los tests de migración:
 *  - [MigrationTestHelper] con los schemas exportados por Room (app/schemas se
 *    expone como assets del source set `test`, ver app/build.gradle.kts).
 *  - Creación de la base en la versión de partida a partir del JSON exportado.
 *  - Corrida de las migraciones y validación del schema resultante contra el
 *    JSON de destino (la validación la hace Room, no este helper).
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
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    protected val context: Context
        get() = ApplicationProvider.getApplicationContext()

    /** Versión a la que quedó la base después de la última migración. */
    private var migratedVersion: Int? = null

    /**
     * Crea la base en la versión [version] usando el schema exportado por Room
     * y la devuelve abierta para poder sembrar datos.
     */
    protected fun createDatabase(version: Int): SupportSQLiteDatabase =
        migrationHelper.createDatabase(TEST_DATABASE_NAME, version)

    /**
     * Corre [migrations] sobre la base creada y valida el schema resultante
     * contra el JSON exportado de la versión [targetVersion].
     *
     * Falla si la migración deja columnas, índices o claves foráneas distintas
     * de las del schema exportado.
     */
    protected fun migrateAndValidate(targetVersion: Int, vararg migrations: Migration) {
        migrationHelper.runMigrationsAndValidate(
            TEST_DATABASE_NAME,
            targetVersion,
            true,
            *migrations
        )
        migratedVersion = targetVersion
    }

    /** Abre la base ya migrada para poder consultarla. */
    protected fun openMigratedDatabase(): SupportSQLiteDatabase {
        val version = requireNotNull(migratedVersion) {
            "la base todavia no se migro: llamá a migrateAndValidate() primero"
        }
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(TEST_DATABASE_NAME)
                .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        ).writableDatabase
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
        return try {
            queryRows(db, sql)
        } finally {
            db.close()
        }
    }

    /**
     * Corre [sql] contra cualquier base abierta y devuelve las filas.
     *
     * Sirve para leer las filas ANTES de la migración (con el
     * [SupportSQLiteDatabase] que devuelve [createDatabase]) y DESPUÉS (con
     * [openMigratedDatabase]), de forma comparable, para poder afirmar que la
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

    companion object {
        const val TEST_DATABASE_NAME = "migration-test.db"
    }
}
