package com.rodrip.precioslocales.comparador.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "price_records",
    foreignKeys = [
        ForeignKey(
            entity = Producto::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = LocalComercial::class,
            parentColumns = ["id"],
            childColumns = ["storeId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["productId"]),
        Index(value = ["storeId"]),
        // Cubre el "último precio por local" de #15: filtra por producto y local y ya viene
        // ordenado por timestamp DESC, así que la consulta no necesita el MAX(timestamp)
        // correlacionado ni un ORDER BY aparte.
        Index(
            value = ["productId", "storeId", "timestamp"],
            orders = [Index.Order.ASC, Index.Order.ASC, Index.Order.DESC],
            name = "index_price_records_product_store_timestamp"
        )
    ]
)
data class RegistroPrecio(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val productId: Long,
    val storeId: Long,
    val price: Double,
    val timestamp: Long = System.currentTimeMillis()
)