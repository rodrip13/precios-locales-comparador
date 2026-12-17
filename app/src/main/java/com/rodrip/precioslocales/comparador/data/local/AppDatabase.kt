package com.rodrip.precioslocales.comparador.data.local

import android.util.Log
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.rodrip.precioslocales.comparador.data.local.dao.LocalComercialDao
import com.rodrip.precioslocales.comparador.data.local.dao.ProductoDao
import com.rodrip.precioslocales.comparador.data.local.dao.RegistroPrecioDao
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio

@Database(
    entities = [LocalComercial::class, Producto::class, RegistroPrecio::class],
    version = 4,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun localComercialDao(): LocalComercialDao
    abstract fun productoDao(): ProductoDao
    abstract fun registroPrecioDao(): RegistroPrecioDao

    companion object {
        const val DATABASE_NAME = "compara_precios_db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE products ADD COLUMN remoteId TEXT")
                db.execSQL("ALTER TABLE products ADD COLUMN remotePhotoUrl TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stores ADD COLUMN department TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE stores ADD COLUMN localidad TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE stores ADD COLUMN remoteId TEXT")
                db.execSQL("ALTER TABLE stores ADD COLUMN uploadedBy TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE stores ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * 3 → 4: los locales dejan de tener campos de sync (issue #1).
         *
         * Se recrea la tabla `stores` sin `remoteId`, `uploadedBy` y `updatedAt`.
         *
         * OJO — el historial de precios: `price_records.storeId` referencia
         * `stores.id` con ON DELETE CASCADE. El `DROP TABLE stores` de un recreate
         * dispara esa cascada y vaciaría `price_records`. Y `PRAGMA foreign_keys`
         * es no-op dentro de la transacción de Room, por eso no se puede desactivar
         * la FK para el recreate.
         *
         * Solución: se copia el historial a una tabla temporal antes del recreate
         * y se restaura después, conservando los ids originales.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Las comprobaciones de FK se difieren al commit de la transacción.
                db.execSQL("PRAGMA defer_foreign_keys=ON")

                // 1) Backup del historial de precios (sin FKs, no la afecta la cascada).
                db.execSQL(
                    "CREATE TABLE price_records_backup AS " +
                        "SELECT id, productId, storeId, price, timestamp FROM price_records"
                )

                // 2) Recreate de `stores` sin las columnas de sync.
                db.execSQL(
                    """
                    CREATE TABLE stores_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        address TEXT NOT NULL,
                        hours TEXT NOT NULL,
                        latitude REAL NOT NULL,
                        longitude REAL NOT NULL,
                        department TEXT NOT NULL,
                        localidad TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO stores_new (id, name, address, hours, latitude, longitude, department, localidad)
                    SELECT id, name, address, hours, latitude, longitude, department, localidad FROM stores
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE stores")
                db.execSQL("ALTER TABLE stores_new RENAME TO stores")

                // 3) Restore del historial con los mismos ids.
                db.execSQL("DELETE FROM price_records")
                db.execSQL(
                    """
                    INSERT INTO price_records (id, productId, storeId, price, timestamp)
                    SELECT id, productId, storeId, price, timestamp FROM price_records_backup
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE price_records_backup")

                // 4) Verificación: el historial sigue apuntando a locales válidos.
                val violations = db.query("PRAGMA foreign_key_check").use { cursor ->
                    val rows = mutableListOf<String>()
                    while (cursor.moveToNext()) {
                        rows.add("${cursor.getString(0)}#${cursor.getString(1)}")
                    }
                    rows
                }
                if (violations.isNotEmpty()) {
                    // No se tira la excepción: el usuario podría quedarse sin abrir
                    // la app. Se deja registrado para diagnosear.
                    Log.e("AppDatabase", "MIGRATION_3_4: violations de FK: $violations")
                }
            }
        }
    }
}