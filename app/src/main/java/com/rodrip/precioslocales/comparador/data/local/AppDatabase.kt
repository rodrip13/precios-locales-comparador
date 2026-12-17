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
    version = 5,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun localComercialDao(): LocalComercialDao
    abstract fun productoDao(): ProductoDao
    abstract fun registroPrecioDao(): RegistroPrecioDao

    companion object {
        const val DATABASE_NAME = "compara_precios_db"

        /**
         * Caracteres que `String.trim()` de Kotlin considera whitespace: espacio, tab,
         * salto de línea, vertical tab, form feed y retorno de carro. Se usan en
         * `TRIM(barcode, ...)` para normalizar igual que lo hace la app al guardar.
         */
        private const val WHITESPACE_CHARS = "' ' || char(9) || char(10) || char(11) || char(12) || char(13)"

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

        /**
         * 4 → 5 (#8): un barcode identifica un producto y solo uno.
         *
         * 1. **Normaliza** el barcode: los productos guardados antes del fix de WS-1 pueden
         *    tenerlo con espacios (" 12345 ") y el pull lo busca por el valor canónico: sin
         *    normalizar, el sync no los encuentra e inserta un duplicado. Va ANTES de la
         *    deduplicación para que " 12345 " y "12345" cuenten como el mismo producto.
         * 2. Deduplica `products` por barcode. El superviviente es el de **menor id**
         *    (consistente con el `ORDER BY id LIMIT 1` de `getProductByBarcode`): conserva su
         *    nombre y su foto, y los precios de los duplicados pasan a ser historial suyo.
         *    Primero se reasignan los `price_records` y DESPUÉS se borran los duplicados: si se
         *    borrara antes, el `ON DELETE CASCADE` de `price_records.productId` se llevaría el
         *    historial. Los productos sin código (NULL o '') NO se deduplican ni se fusionan.
         * 3. Índice único **parcial** sobre barcode: con duplicados presentes el
         *    `CREATE UNIQUE INDEX` falla, así que va después de la deduplicación. Es parcial
         *    para que los productos sin barcode puedan repetirse.
         * 4. Índice `(productId, storeId, timestamp DESC)` que necesita #15.
         *
         * La migración no puede fallar: el índice único se crea al final, cuando ya no hay
         * dos productos con el mismo barcode, y los productos sin código quedan fuera del
         * índice (es parcial).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1a) Barcode con espacios → canónico (sin espacios).
                //     TRIM(X, Y) quita los caracteres de Y de los dos extremos; el set
                //     incluye los whitespace que `String.trim()` de Kotlin considera tales.
                db.execSQL(
                    """
                    UPDATE products SET barcode = TRIM(barcode, $WHITESPACE_CHARS)
                    WHERE barcode IS NOT NULL
                      AND TRIM(barcode, $WHITESPACE_CHARS) != ''
                      AND barcode != TRIM(barcode, $WHITESPACE_CHARS)
                    """.trimIndent()
                )

                // 1b) Un barcode de solo espacios no es un código: queda vacío, así no entra
                //     al índice único (que ignora los vacíos) y no puede hacer fallar la
                //     creación del índice.
                db.execSQL(
                    """
                    UPDATE products SET barcode = ''
                    WHERE barcode IS NOT NULL
                      AND barcode != ''
                      AND TRIM(barcode, $WHITESPACE_CHARS) = ''
                    """.trimIndent()
                )

                // 2a) Reasignar los precios al producto superviviente (menor id por barcode).
                //     Solo entra lo que tiene barcode con valor: si el producto no tiene
                //     código, su historial queda intacto y no se fusiona con otro producto.
                db.execSQL(
                    """
                    UPDATE price_records
                    SET productId = (
                        SELECT MIN(p.id) FROM products p
                        WHERE p.barcode = (
                            SELECT p2.barcode FROM products p2 WHERE p2.id = price_records.productId
                        )
                    )
                    WHERE EXISTS (
                        SELECT 1 FROM products p2
                        WHERE p2.id = price_records.productId
                          AND p2.barcode IS NOT NULL
                          AND p2.barcode != ''
                    )
                    """.trimIndent()
                )

                // 2b) Borrar los duplicados. A esta altura ningún price_record apunta a ellos,
                //     así que el CASCADE no borra historial.
                db.execSQL(
                    """
                    DELETE FROM products
                    WHERE barcode IS NOT NULL
                      AND barcode != ''
                      AND id > (
                          SELECT MIN(p2.id) FROM products p2 WHERE p2.barcode = products.barcode
                      )
                    """.trimIndent()
                )

                // 3) Índice único parcial sobre barcode.
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS index_products_barcode
                    ON products(barcode)
                    WHERE barcode IS NOT NULL AND barcode != ''
                    """.trimIndent()
                )

                // 4) Índice del "último precio por local" que usa #15.
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS index_price_records_product_store_timestamp
                    ON price_records(productId, storeId, timestamp DESC)
                    """.trimIndent()
                )
            }
        }

        /**
         * Bases nuevas: Room crea el índice de barcode COMPLETO (no puede expresar un índice
         * parcial en `@Entity(indices=...)`) y la sync inserta productos con barcode "" (ver
         * `SyncManager`), así que con el índice completo el segundo producto remoto sin código
         * reventaría con `UNIQUE constraint failed`. Se reemplaza por el mismo índice parcial
         * que crea la migración 4→5.
         */
        val CALLBACK = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                db.execSQL("DROP INDEX IF EXISTS index_products_barcode")
                db.execSQL(
                    """
                    CREATE UNIQUE INDEX index_products_barcode
                    ON products(barcode)
                    WHERE barcode IS NOT NULL AND barcode != ''
                    """.trimIndent()
                )
            }
        }
    }
}
