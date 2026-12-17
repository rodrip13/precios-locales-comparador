package com.rodrip.precioslocales.comparador.ui.products

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.RegistroPrecio
import com.rodrip.precioslocales.comparador.data.local.entity.displayImageUrl
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rodrip.precioslocales.comparador.data.local.model.ProductWithPrice
import com.rodrip.precioslocales.comparador.data.local.model.StoreWithPrice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProductListScreen(
    viewModel: ProductViewModel,
    storeId: Long,
    onAddProduct: () -> Unit,
    onEditProduct: (Long) -> Unit,
    onNavigateBack: () -> Unit,
    onProductClick: (Long) -> Unit
) {
    // remember: sin esto, cada recomposición crea un StateFlow nuevo (stateIn dentro del
    // composable), que reinicia la suscripción a Room y hace parpadear la lista vacía.
    val productsWithPrices by remember(storeId) {
        viewModel.getProductsWithPricesByStore(storeId)
    }.collectAsStateWithLifecycle()
    var storeName by remember { mutableStateOf("") }

    // Producto pendiente de borrar: el borrado pide confirmación (issue #7).
    var pendingDelete by remember { mutableStateOf<Producto?>(null) }

    // Historial del producto en ESTE local y locales donde todavía tiene precio.
    val deleteHistoryFlow: Flow<List<RegistroPrecio>?> = remember(pendingDelete?.id) {
        pendingDelete?.let { viewModel.getPriceHistory(it.id, storeId) } ?: emptyFlow()
    }
    val deleteHistory by deleteHistoryFlow.collectAsState(initial = null)

    val deleteStoresFlow: Flow<List<StoreWithPrice>?> = remember(pendingDelete?.id) {
        pendingDelete?.let { viewModel.getStoresWithPricesForProduct(it.id) } ?: emptyFlow()
    }
    val deleteStores by deleteStoresFlow.collectAsState(initial = null)

    LaunchedEffect(storeId) {
        viewModel.getStoreById(storeId)?.let {
            storeName = it.name
        }
    }

    // ── Confirmación de borrado ───────────────────────────────────────────────
    pendingDelete?.let { product ->
        val history = deleteHistory
        val otrosLocales = deleteStores?.count { it.store.id != storeId }
        // Mientras no sepamos cuántos registros hay, no se puede confirmar:
        // borrando con los datos a medias, el CASCADE se llevaría los precios
        // de los otros locales sin avisar.
        val listoParaBorrar = history != null && otrosLocales != null
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Borrar producto") },
            text = {
                Column {
                    Text("¿Borrar \"${product.name}\" de $storeName?")
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            history == null -> "Contando los precios registrados..."
                            history.isEmpty() -> "Este producto no tiene precios registrados en este local."
                            history.size == 1 -> "Se borra 1 registro de precio de este local."
                            else -> "Se borran ${history.size} registros de precio de este local."
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            otrosLocales == null -> ""
                            otrosLocales > 0 -> "El producto se mantiene en los $otrosLocales ${if (otrosLocales == 1) "local" else "locales"} donde todavía tiene precio."
                            else -> "El producto se borra por completo: no tiene precios en ningún otro local."
                        }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val registros = history ?: emptyList()
                        // 1. Se borran solo los registros de precio de este local.
                        registros.forEach { viewModel.deletePriceRecord(it) }
                        // 2. El producto solo se borra si no le quedan precios en ningún local
                        //    (si le quedaran, borrarlo se llevaría sus precios en cascada).
                        if (otrosLocales == 0) {
                            viewModel.deleteProduct(product)
                        }
                        pendingDelete = null
                    },
                    enabled = listoParaBorrar
                ) { Text("Borrar") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancelar") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Productos - $storeName") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAddProduct) {
                Icon(Icons.Rounded.Add, contentDescription = "Agregar Producto")
            }
        }
    ) { padding ->
        if (productsWithPrices.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Rounded.Inventory2,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        "No hay productos en este local",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        "Toca el botón + para agregar uno",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(productsWithPrices) { item ->
                    ProductItem(
                        product = item.product,
                        price = item.price,
                        onClick = { onProductClick(item.product.id) },
                        onEdit = { onEditProduct(item.product.id) },
                        onDelete = { pendingDelete = item.product }
                    )
                }
            }
        }
    }
}

@Composable
fun ProductItem(
    product: Producto,
    price: Double,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .padding(8.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Card(
                modifier = Modifier.size(60.dp),
                shape = MaterialTheme.shapes.small
            ) {
                AsyncImage(
                    model = product.displayImageUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    placeholder = rememberVectorPainter(image = Icons.Rounded.Inventory2),
                    error = rememberVectorPainter(image = Icons.Rounded.Inventory2)
                )
            }
            
            Spacer(modifier = Modifier.width(12.dp))
            
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = product.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = product.weightQuantity,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "$ ${"%.2f".format(price)}",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }

            Column {
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Editar",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = "Eliminar",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
