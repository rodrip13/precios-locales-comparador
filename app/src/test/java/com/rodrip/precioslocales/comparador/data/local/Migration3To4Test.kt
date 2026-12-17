package com.rodrip.precioslocales.comparador.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test de la migración 3 → 4 (issue #1: los locales no deben salir del teléfono).
 *
 * La migración borra las columnas de sync (`remoteId`, `uploadedBy`, `updatedAt`)
 * de la tabla `stores`, así que hay que recrearla. El detalle crítico: `price_records.storeId`
 * referencia `stores.id` con ON DELETE CASCADE, y el `DROP TABLE` del recreate dispara esa
 * cascada. Si el backup está mal, el usuario pierde su historial de precios.
 *
 * Lo que se verifica acá:
 *  - `price_records` conserva las mismas filas, con los mismos ids y los mismos precios.
 *  - Los locales sobreviven con sus datos.
 *  - Las columnas de sync desaparecieron.
 *  - `PRAGMA foreign_key_check` no reporta violaciones.
 *
 * El `migrateAndValidate` ya valida columnas, tipos, nullability, índices y FKs contra el
 * `4.json`; lo de arriba es la aserción de que el historial no se perdió.
 */
class Migration3To4Test : RoomMigrationTestCase() {

    @Test
    fun migra_3_a_4_conservando_los_registros_de_precios() {
        val db = createDatabase(3)

        // Un local ya sincronizado (columnas viejas con valores) y uno sin
        // sincronizar (remoteId null, uploadedBy vacío, updatedAt 0).
        db.execSQL(
            """INSERT INTO stores (id, name, address, hours, latitude, longitude, department, localidad, remoteId, uploadedBy, updatedAt)
               VALUES (1, 'Tienda', 'Calle 1', '09:00-20:00', -34.9, -56.1, 'Montevideo', 'Centro', 'remote-1', 'uid-1', 1700000000000)"""
        )
        db.execSQL(
            """INSERT INTO stores (id, name, address, hours, latitude, longitude, department, localidad, remoteId, uploadedBy, updatedAt)
               VALUES (2, 'Almacen', 'Calle 2', '09:00-18:00', -34.8, -56.0, 'Montevideo', 'Centro', NULL, '', 0)"""
        )
        db.execSQL(
            """INSERT INTO products (id, barcode, name, weightQuantity, photoUri, createdAt, remoteId, remotePhotoUrl)
               VALUES (1, '7790310802019', 'Leche', '1 L', NULL, 1700000000000, NULL, NULL)"""
        )
        db.execSQL("INSERT INTO price_records (id, productId, storeId, price, timestamp) VALUES (1, 1, 1, 850.0, 1700000000000)")
        db.execSQL("INSERT INTO price_records (id, productId, storeId, price, timestamp) VALUES (2, 1, 1, 900.0, 1700000001000)")
        db.execSQL("INSERT INTO price_records (id, productId, storeId, price, timestamp) VALUES (3, 1, 2, 800.0, 1700000002000)")

        val preciosAntes = queryRows(db, "SELECT id, productId, storeId, price, timestamp FROM price_records ORDER BY id")
        val localesAntes = queryRows(db, "SELECT id, name, department, localidad FROM stores ORDER BY id")
        db.close()

        migrateAndValidate(4, AppDatabase.MIGRATION_3_4)

        // 1) El historial conserva las mismas filas, con los mismos ids y precios.
        val preciosDespues = queryMigrated("SELECT id, productId, storeId, price, timestamp FROM price_records ORDER BY id")
        assertEquals(preciosAntes, preciosDespues)
        assertEquals(listOf(1L, 1L, 1L, 850.0, 1700000000000L), preciosDespues[0])

        // 2) Los locales sobreviven con sus datos.
        val localesDespues = queryMigrated("SELECT id, name, department, localidad FROM stores ORDER BY id")
        assertEquals(localesAntes, localesDespues)

        // 3) Las columnas de sync desaparecieron de `stores`.
        val columnas = queryMigrated("PRAGMA table_info(stores)").map { it[1] }
        assertEquals(
            listOf("id", "name", "address", "hours", "latitude", "longitude", "department", "localidad"),
            columnas
        )

        // 4) No quedan violaciones de FK: el historial sigue apuntando a locales válidos.
        assertTrue(queryMigrated("PRAGMA foreign_key_check").isEmpty())
    }
}
