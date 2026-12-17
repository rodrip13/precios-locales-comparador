package com.rodrip.precioslocales.comparador.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * `barcode` es único: un código de barras identifica un solo producto.
 *
 * Room no puede expresar un índice PARCIAL en `@Entity(indices=...)`, así que el índice real
 * en la base es `CREATE UNIQUE INDEX index_products_barcode ON products(barcode)
 * WHERE barcode IS NOT NULL AND barcode != ''` (lo crea la migración 4→5 y, en las bases
 * nuevas, el callback `AppDatabase.CALLBACK`). Los productos sin código pueden repetirse.
 *
 * La validación de Room lee los índices con PRAGMA index_xinfo, que no expone la cláusula
 * WHERE: el índice parcial valida igual que esta declaración.
 */
@Entity(
    tableName = "products",
    indices = [
        Index(
            value = ["barcode"],
            unique = true,
            name = "index_products_barcode"
        )
    ]
)
data class Producto(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val barcode: String?,
    val name: String,
    val weightQuantity: String,
    val photoUri: String?,
    val createdAt: Long = System.currentTimeMillis(),
    val remoteId: String? = null,
    val remotePhotoUrl: String? = null
)

/**
 * Retorna la mejor URL de imagen disponible: primero la local, luego la remota (Cloudinary).
 * Propiedad de extensión para no afectar el esquema de Room.
 */
val Producto.displayImageUrl: String?
    get() = photoUri ?: remotePhotoUrl
