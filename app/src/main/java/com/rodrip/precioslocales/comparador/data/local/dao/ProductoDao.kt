package com.rodrip.precioslocales.comparador.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.model.ProductWithPrice
import kotlinx.coroutines.flow.Flow

@Dao
interface ProductoDao {
    @Query("SELECT * FROM products ORDER BY name ASC")
    fun getAllProducts(): Flow<List<Producto>>

    @Query("SELECT * FROM products WHERE id = :id")
    suspend fun getProductById(id: Long): Producto?

    /** Versión Flow: emite cada vez que el producto cambia en la base de datos. */
    @Query("SELECT * FROM products WHERE id = :id")
    fun getProductByIdFlow(id: Long): Flow<Producto?>

    /**
     * Un barcode identifica un solo producto (#8). Con el índice único parcial, el resultado
     * es único; el ORDER BY id deja el comportamiento determinista igual con el índice.
     *
     * El `barcode != ''` NO es redundante: el índice `index_products_barcode` es parcial
     * (`WHERE barcode IS NOT NULL AND barcode != ''`) y SQLite solo lo usa si el WHERE de la
     * consulta incluye esa condición. Sin el término, `WHERE barcode = ?` hace full scan.
     */
    @Query("SELECT * FROM products WHERE barcode = :barcode AND barcode != '' ORDER BY id LIMIT 1")
    suspend fun getProductByBarcode(barcode: String): Producto?

    /**
     * Producto con ese barcode que NO sea el indicado: sirve para detectar la colisión al
     * editar una ficha y asignarle el código de otro producto.
     *
     * El `barcode != ''` mantiene la consulta en el índice parcial `index_products_barcode`
     * (mismo motivo que en [getProductByBarcode]): sin ese término el planner hace full scan.
     */
    @Query("SELECT * FROM products WHERE barcode = :barcode AND barcode != '' AND id != :excludeId ORDER BY id LIMIT 1")
    suspend fun getProductByBarcodeExcluding(barcode: String, excludeId: Long): Producto?

    @Query("SELECT * FROM products WHERE remoteId IS NULL")
    suspend fun getUnsynced(): List<Producto>

    @Query("SELECT * FROM products WHERE remoteId IS NOT NULL AND remotePhotoUrl IS NULL AND photoUri IS NOT NULL")
    suspend fun getProductsMissingRemotePhoto(): List<Producto>

    @Query("SELECT * FROM products WHERE remotePhotoUrl IS NOT NULL AND photoUri IS NULL")
    suspend fun getProductsMissingLocalPhoto(): List<Producto>

    @Query("UPDATE products SET remoteId = :remoteId, remotePhotoUrl = :remotePhotoUrl WHERE id = :localId")
    suspend fun updateSyncInfo(localId: Long, remoteId: String, remotePhotoUrl: String?)

    @Query("UPDATE products SET remotePhotoUrl = :remotePhotoUrl WHERE id = :localId")
    suspend fun updateRemotePhotoUrl(localId: Long, remotePhotoUrl: String)

    companion object {
        /**
         * Busqueda por nombre o codigo de barras (#12).
         *
         * Son dos consultas unidas con UNION: la de nombre es un `LIKE` (no puede
         * usar indice) y la de barcode tiene que llevar los terminos del indice
         * parcial `index_products_barcode` (`barcode IS NOT NULL AND barcode != ''`):
         * SQLite solo usa un indice parcial si el WHERE de la consulta incluye la
         * condicion del indice. Con un solo `OR` el planner no puede elegir indice
         * y hace full scan.
         */
        const val SEARCH_BY_NAME_OR_BARCODE = """
            SELECT * FROM products WHERE name LIKE '%' || :query || '%'
            UNION
            SELECT * FROM products WHERE barcode = :query AND barcode IS NOT NULL AND barcode != ''
            ORDER BY name ASC
        """

        /** Igual que [SEARCH_BY_NAME_OR_BARCODE] pero con tope de resultados. */
        const val SEARCH_BY_NAME_OR_BARCODE_LIMITED = """
            SELECT * FROM products WHERE name LIKE '%' || :query || '%'
            UNION
            SELECT * FROM products WHERE barcode = :query AND barcode IS NOT NULL AND barcode != ''
            ORDER BY name ASC LIMIT 8
        """
    }

    @Query(SEARCH_BY_NAME_OR_BARCODE)
    fun searchProducts(query: String): Flow<List<Producto>>

    /** Version suspend (una sola emision) para usar dentro de flow builders y coroutines. */
    @Query(SEARCH_BY_NAME_OR_BARCODE_LIMITED)
    suspend fun searchProductsOnce(query: String): List<Producto>

    /**
     * Último precio por producto en un local, determinista (#15).
     *
     * Con `timestamp = (SELECT MAX(timestamp) ...)` dos registros del mismo producto en el
     * mismo milisegundo devolvían el producto duplicado en la lista. Ahora se busca el
     * registro concreto (`ORDER BY timestamp DESC, id DESC LIMIT 1`): uno por producto y
     * siempre el mismo.
     */
    @Query("""
        SELECT p.*, pr.price as price, pr.timestamp as lastUpdate
        FROM products p
        INNER JOIN (
            SELECT pr1.productId, pr1.price, pr1.timestamp
            FROM price_records pr1
            WHERE pr1.storeId = :storeId
              AND pr1.id = (
                  SELECT pr2.id FROM price_records pr2
                  WHERE pr2.storeId = pr1.storeId AND pr2.productId = pr1.productId
                  ORDER BY pr2.timestamp DESC, pr2.id DESC
                  LIMIT 1
              )
        ) pr ON p.id = pr.productId
        ORDER BY p.name ASC
    """)
    fun getProductsWithPricesByStore(storeId: Long): Flow<List<ProductWithPrice>>

    /**
     * Sin `onConflict = REPLACE`: con el índice único de barcode, un REPLACE ante un barcode
     * duplicado BORRA el producto existente y, en cascada, todo su historial de precios.
     * Ahora un barcode repetido falla explícitamente y se resuelve en la capa de arriba
     * (merge por barcode o error al editar).
     */
    @Insert
    suspend fun insertProduct(product: Producto): Long

    @Update
    suspend fun updateProduct(product: Producto)

    @Delete
    suspend fun deleteProduct(product: Producto)
}
