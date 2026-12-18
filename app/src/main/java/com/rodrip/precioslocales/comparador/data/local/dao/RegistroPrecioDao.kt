package com.rodrip.precioslocales.comparador.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.local.model.CsvExportRow
import com.rodrip.precioslocales.comparador.data.local.model.PriceFreshness
import com.rodrip.precioslocales.comparador.data.local.model.StoreWithPrice
import kotlinx.coroutines.flow.Flow

@Dao
interface RegistroPrecioDao {
    @Query("SELECT * FROM price_records WHERE productId = :productId ORDER BY timestamp DESC")
    fun getPriceHistoryForProduct(productId: Long): Flow<List<RegistroPrecio>>

    @Query("SELECT * FROM price_records WHERE productId = :productId AND storeId = :storeId ORDER BY timestamp DESC")
    fun getPriceHistoryForProductAtStore(productId: Long, storeId: Long): Flow<List<RegistroPrecio>>

    /**
     * Registros de precio de un local (#7).
     *
     * Al borrar el local, el CASCADE de `price_records.storeId -> stores.id` se lleva
     * TODOS sus registros de precio: el contador tiene que decir cuántos registros
     * mueren, no cuántos productos tienen precio. Un local puede tener 3 productos
     * con 5 registros de precio en total.
     */
    @Query("SELECT COUNT(*) FROM price_records WHERE storeId = :storeId")
    suspend fun countPriceRecordsForStore(storeId: Long): Int

    /**
     * Último precio por local, determinista (#15).
     *
     * Antes se resolvía con `timestamp = (SELECT MAX(timestamp) ...)`: si dos registros del
     * mismo local caían en el mismo milisegundo, el join devolvía DOS filas para el mismo
     * local. Ahora se busca el registro concreto (`ORDER BY timestamp DESC, id DESC LIMIT 1`),
     * así que hay exactamente uno por local y el desempate es siempre el mismo.
     *
     * La subconsulta correlacionada la cubre el índice `(productId, storeId, timestamp DESC)`
     * que crea la migración 4→5.
     */
    @Query("""
        SELECT s.*, pr.price as price, pr.timestamp as lastUpdate
        FROM stores s
        INNER JOIN (
            SELECT pr1.storeId, pr1.price, pr1.timestamp
            FROM price_records pr1
            WHERE pr1.productId = :productId
              AND pr1.id = (
                  SELECT pr2.id FROM price_records pr2
                  WHERE pr2.productId = pr1.productId AND pr2.storeId = pr1.storeId
                  ORDER BY pr2.timestamp DESC, pr2.id DESC
                  LIMIT 1
              )
        ) pr ON s.id = pr.storeId
        ORDER BY pr.price ASC
    """)
    fun getStoresWithPricesForProduct(productId: Long): Flow<List<StoreWithPrice>>

    /**
     * El precio actual más barato entre los locales (#15): el último precio de cada local
     * (no el mínimo histórico) y solo de los que están vigentes.
     *
     * Antes devolvía `ORDER BY price ASC LIMIT 1` sobre TODO el historial: el "más barato"
     * podía ser un precio de hace meses. La firma se mantiene porque `MainRepository` la
     * expone tal cual.
     */
    @Query("""
        SELECT pr.id, pr.productId, pr.storeId, pr.price, pr.timestamp
        FROM price_records pr
        WHERE pr.productId = :productId
          AND pr.id = (
              SELECT pr2.id FROM price_records pr2
              WHERE pr2.productId = pr.productId AND pr2.storeId = pr.storeId
              ORDER BY pr2.timestamp DESC, pr2.id DESC
              LIMIT 1
          )
          AND pr.timestamp >= :minTimestamp
        ORDER BY pr.price ASC
        LIMIT 1
    """)
    suspend fun getCheapestCurrentPriceForProduct(
        productId: Long,
        minTimestamp: Long
    ): RegistroPrecio?

    /** Igual que [getCheapestCurrentPriceForProduct] pero con el umbral de vigencia. */
    suspend fun getCheapestPriceForProduct(productId: Long): RegistroPrecio? =
        getCheapestCurrentPriceForProduct(productId, PriceFreshness.freshSince())

    @Query("""
        SELECT p.name as productName, p.barcode as barcode, p.weightQuantity as weightQuantity, 
               s.name as storeName, s.address as storeAddress, pr.price as price, pr.timestamp as timestamp
        FROM price_records pr
        INNER JOIN products p ON pr.productId = p.id
        INNER JOIN stores s ON pr.storeId = s.id
        ORDER BY pr.timestamp DESC
    """)
    suspend fun getAllRecordsForExport(): List<CsvExportRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPriceRecord(record: RegistroPrecio): Long

    @Update
    suspend fun updatePriceRecord(record: RegistroPrecio)

    @Delete
    suspend fun deletePriceRecord(record: RegistroPrecio)
}