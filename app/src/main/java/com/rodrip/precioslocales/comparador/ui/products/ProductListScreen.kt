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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.rodrip.precioslocales.comparador.R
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
    // El valor inicial null distingue "cargando" de "no hay precios": con
    // collectAsStateWithLifecycle el valor inicial sigue siendo el del flow.
    val deleteHistory by deleteHistoryFlow.collectAsStateWithLifecycle(initialValue = null)

    val deleteStoresFlow: Flow<List<StoreWithPrice>?> = remember(pendingDelete?.id) {
        pendingDelete?.let { viewModel.getStoresWithPricesForProduct(it.id) } ?: emptyFlow()
    }
    val deleteStores by deleteStoresFlow.collectAsStateWithLifecycle(initialValue = null)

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
            title = { Text(stringResource(R.string.product_list_delete_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.product_list_delete_confirm, product.name, storeName))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            history == null -> stringResource(R.string.product_list_delete_counting)
                            history.isEmpty() -> stringResource(R.string.product_list_delete_no_prices)
                            else -> pluralStringResource(
                                R.plurals.product_list_delete_records,
                                history.size,
                                history.size
                            )
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            otrosLocales == null -> ""
                            otrosLocales > 0 -> pluralStringResource(
                                R.plurals.product_list_delete_keeps,
                                otrosLocales,
                                otrosLocales
                            )
                            else -> stringResource(R.string.product_list_delete_completely)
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
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.product_list_title, storeName)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAddProduct) {
                Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.cd_add_product))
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
                        stringResource(R.string.product_list_empty),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        stringResource(R.string.product_list_empty_hint),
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
            .clickable(onClick = onClick, role = Role.Button),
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
                    text = stringResource(R.string.price_amount, "%.2f".format(price)),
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
                        contentDescription = stringResource(R.string.cd_edit),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.cd_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
