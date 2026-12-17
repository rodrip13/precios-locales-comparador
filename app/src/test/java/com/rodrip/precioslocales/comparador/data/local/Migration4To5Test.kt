package com.rodrip.precioslocales.comparador.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Migración 4 → 5 (#8): un barcode identifica un producto y solo uno.
 *
 * Lo que no puede pasar:
 *  - que se pierda historial de precios al deduplicar (por eso los `price_records` se
 *    reasignan al superviviente ANTES de borrar los duplicados),
 *  - que dos productos sin código (NULL o '') se fusionen en uno,
 *  - que quede algún `price_record` apuntando a un producto que ya no existe.
 */
class Migration4To5Test : RoomMigrationTestCase() {

    @Test
    fun migra_4_a_5_deduplicando_barcode_sin_perder_historial() {
        val db = createDatabase(4)

        // Dos locales.
        db.execSQL(
            "INSERT INTO stores (id, name, address, hours, latitude, longitude, department, localidad) " +
                "VALUES (1, 'Tienda Uno', 'Dir 1', '9-21', -34.90, -56.16, 'Montevideo', 'Centro')"
        )
        db.execSQL(
            "INSERT INTO stores (id, name, address, hours, latitude, longitude, department, localidad) " +
                "VALUES (2, 'Tienda Dos', 'Dir 2', '9-21', -34.91, -56.17, 'Montevideo', 'Centro')"
        )

        // Productos: un barcode duplicado (1 y 2), uno propio (3) y productos sin código:
        // dos con barcode NULL (4 y 5) y dos con barcode vacío (6 y 7).
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (1, '111111', 'Leche', '1L', 'leche.jpg', 100)"
        )
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (2, '111111', 'Leche duplicada', '1L', 'leche2.jpg', 200)"
        )
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (3, '222222', 'Gaseosa', '1.5L', 'gaseosa.jpg', 300)"
        )
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (4, NULL, 'Pan sin código A', '1kg', NULL, 400)"
        )
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (5, NULL, 'Pan sin código B', '1kg', NULL, 500)"
        )
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (6, '', 'Arroz sin código A', '1kg', NULL, 600)"
        )
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (7, '', 'Arroz sin código B', '1kg', NULL, 700)"
        )

        // Historial repartido: el duplicado tiene su propio precio y cada producto sin
        // código también.
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (1, 1, 1, 10.0, 1000)"
        )
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (2, 2, 2, 20.0, 2000)"
        )
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (3, 3, 1, 30.0, 3000)"
        )
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (4, 4, 1, 40.0, 4000)"
        )
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (5, 5, 1, 50.0, 5000)"
        )
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (6, 6, 1, 60.0, 6000)"
        )
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (7, 7, 1, 70.0, 7000)"
        )

        val preciosAntes = queryRows(
            db,
            "SELECT id, productId, storeId, price, timestamp FROM price_records ORDER BY id"
        )
        db.close()

        // La validación del schema la hace Room contra el 5.json exportado.
        migrateAndValidate(5, AppDatabase.MIGRATION_4_5)

        val preciosDespues = queryMigrated(
            "SELECT id, productId, storeId, price, timestamp FROM price_records ORDER BY id"
        )

        // (1) Mismo número de filas: la dedup no puede comerse historial.
        assertEquals(7, preciosAntes.size)
        assertEquals(preciosAntes.size, preciosDespues.size)

        // (2) El duplicado se borra y su precio queda como historial del superviviente
        // (el de menor id), sin perder la fila ni cambiar su precio ni su timestamp.
        assertEquals(
            listOf(1L),
            queryMigrated("SELECT id FROM products WHERE barcode = '111111'").flatten()
        )
        assertEquals(listOf(2L, 1L, 2L, 20.0, 2000L), preciosDespues[1])

        // (3) Los productos sin código NO se fusionan entre sí: cada uno conserva su
        // historial (productId 4, 5, 6 y 7 siguen apuntando a su propio producto).
        assertEquals(listOf(4L, 4L, 1L, 40.0, 4000L), preciosDespues[3])
        assertEquals(listOf(5L, 5L, 1L, 50.0, 5000L), preciosDespues[4])
        assertEquals(listOf(6L, 6L, 1L, 60.0, 6000L), preciosDespues[5])
        assertEquals(listOf(7L, 7L, 1L, 70.0, 7000L), preciosDespues[6])

        // (4) Ningún price_record quedó apuntando a un producto borrado.
        assertEquals(
            listOf(0L),
            queryMigrated(
                "SELECT COUNT(*) FROM price_records " +
                    "WHERE productId NOT IN (SELECT id FROM products)"
            ).flatten()
        )

        // (5) Los productos sin código siguen siendo productos distintos.
        assertEquals(
            listOf(4L, 5L),
            queryMigrated("SELECT id FROM products WHERE barcode IS NULL ORDER BY id").flatten()
        )
        assertEquals(
            listOf(6L, 7L),
            queryMigrated("SELECT id FROM products WHERE barcode = '' ORDER BY id").flatten()
        )

        // (6) El índice único parcial existe y los productos sin código pueden repetirse.
        val definicionIndice = queryMigrated(
            "SELECT sql FROM sqlite_master WHERE type = 'index' " +
                "AND name = 'index_products_barcode'"
        ).flatten()
        assertEquals(1, definicionIndice.size)
        val sqlIndice = definicionIndice[0] as String
        assertTrue(sqlIndice.contains("UNIQUE"))
        assertTrue(sqlIndice.contains("WHERE"))
        assertTrue(sqlIndice.contains("barcode != ''"))
    }
}
