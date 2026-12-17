package com.rodrip.precioslocales.comparador.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Migración 2->3.
 *
 * MIGRATION_2_3 agrega a `stores` las columnas department, localidad,
 * remoteId, uploadedBy y updatedAt. La migración no puede tocar `products`
 * ni `price_records`.
 *
 * El schema de partida (2.json) y el de destino (3.json) están exportados por
 * Room en app/schemas.
 */
class Migration2To3Test : RoomMigrationTestCase() {

    @Test
    fun migra_2_a_3_conservando_los_registros_de_precios() {
        val db = createDatabase(2)
        db.execSQL(
            "INSERT INTO stores (id, name, address, hours, latitude, longitude) " +
                "VALUES (1, 'Tienda Uno', 'Av. Siempreviva 742', '9-18', -34.6037, -58.3816)"
        )
        db.execSQL(
            "INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt) " +
                "VALUES (1, '7791234567890', 'Leche', '1 L', NULL, 1700000000000)"
        )
        db.execSQL(
            "INSERT INTO price_records (id, productId, storeId, price, timestamp) " +
                "VALUES (1, 1, 1, 25.5, 1700000000000)"
        )
        db.close()

        // valida el schema resultante contra 3.json
        migrateAndValidate(3, AppDatabase.MIGRATION_2_3)

        // price_records no se toca: mismas filas, mismos ids, mismos valores
        val precios = queryMigrated(
            "SELECT id, productId, storeId, price, timestamp FROM price_records"
        )
        assertEquals(1, precios.size)
        assertEquals(listOf(1L, 1L, 1L, 25.5, 1700000000000L), precios[0])

        // products tampoco se toca
        val productos = queryMigrated("SELECT id, barcode, name FROM products")
        assertEquals(1, productos.size)
        assertEquals(listOf(1L, "7791234567890", "Leche"), productos[0])
    }

    @Test
    fun migra_2_a_3_agrega_las_columnas_nuevas_con_sus_defaults() {
        val db = createDatabase(2)
        db.execSQL(
            "INSERT INTO stores (id, name, address, hours, latitude, longitude) " +
                "VALUES (1, 'Tienda Uno', 'Av. Siempreviva 742', '9-18', -34.6037, -58.3816)"
        )
        db.close()

        migrateAndValidate(3, AppDatabase.MIGRATION_2_3)

        val stores = queryMigrated(
            "SELECT department, localidad, remoteId, uploadedBy, updatedAt FROM stores WHERE id = 1"
        )
        assertEquals(1, stores.size)
        assertEquals(listOf("", "", null, "", 0L), stores[0])
    }
}
