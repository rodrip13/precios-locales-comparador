package com.rodrip.precioslocales.comparador.ui.products

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.rodrip.precioslocales.comparador.R
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.displayImageUrl
import com.rodrip.precioslocales.comparador.data.local.model.StoreWithPrice
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProductComparisonScreen(
    viewModel: ProductViewModel,
    productId: Long,
    onNavigateBack: () -> Unit,
    onHistoryClick: (Long, Long) -> Unit,
    onEditProduct: (Long) -> Unit
) {
    // remember: sin esto, cada recomposición crea un StateFlow nuevo (stateIn dentro del
    // composable), que reinicia la suscripción a Room y hace parpadear la lista vacía.
    val storesWithPrices by remember(productId) {
        viewModel.getStoresWithPricesForProduct(productId)
    }.collectAsStateWithLifecycle()
    val product by remember(productId) {
        viewModel.getProductByIdFlow(productId)
    }.collectAsStateWithLifecycle()

    // El badge va al precio VIGENTE más barato (#15): un precio desactualizado no puede
    // ganar el "¡MEJOR PRECIO!", aunque sea el más bajo de la lista.
    val cheapestFreshIndex = storesWithPrices.indexOfFirst { !it.isStale }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.comparison_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
                actions = {
                    if (product != null) {
                        IconButton(onClick = { onEditProduct(productId) }) {
                            Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.cd_edit_product))
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            product?.let { p ->
                ProductHeader(p)
            }

            if (storesWithPrices.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.comparison_no_records))
                }
            } else {
                Text(
                    text = stringResource(R.string.comparison_availability),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(16.dp)
                )
                
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    itemsIndexed(storesWithPrices) { index, item ->
                        StoreComparisonItem(
                            item = item,
                            isCheapest = index == cheapestFreshIndex,
                            onClick = { onHistoryClick(productId, item.store.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ProductHeader(product: Producto) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Card(
                modifier = Modifier.size(80.dp),
                shape = MaterialTheme.shapes.medium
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
            Spacer(modifier = Modifier.width(16.dp))
            Column {
                Text(
                    text = product.name,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = product.weightQuantity,
                    style = MaterialTheme.typography.bodyLarge
                )
                if (!product.barcode.isNullOrEmpty()) {
                    Text(
                        text = stringResource(R.string.comparison_barcode, product.barcode),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

fun Double.toLocalPriceAndSimbol(): String {
    val formatter = NumberFormat.getCurrencyInstance(Locale.getDefault())
    return formatter.format(this)
}

@Composable
fun StoreComparisonItem(
    item: StoreWithPrice,
    isCheapest: Boolean,
    onClick: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }
    val backgroundColor = if (isCheapest) Color(0xFFE8F5E9) else MaterialTheme.colorScheme.surface
    val contentColor = if (isCheapest) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onSurface

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable(onClick = onClick, role = Role.Button),
        colors = CardDefaults.cardColors(
            containerColor = backgroundColor,
            contentColor = contentColor
        ),
        border = if (isCheapest) BorderStroke(2.dp, Color(0xFF4CAF50)) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = if (isCheapest) 4.dp else 1.dp)
    ) {
        Column {
            if (isCheapest) {
                Surface(
                    color = Color(0xFF4CAF50),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.comparison_best_price),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(vertical = 2.dp, horizontal = 12.dp)
                    )
                }
            }
            
            Row(
                modifier = Modifier
                    .padding(16.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.store.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = item.store.address,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = stringResource(R.string.comparison_updated, dateFormat.format(Date(item.lastUpdate))),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isCheapest) Color(0xFF2E7D32) else MaterialTheme.colorScheme.outline
                    )
                    if (item.isStale) {
                        // El precio sigue en pantalla, pero avisado: no es el "mejor precio"
                        // vigente y la comparación no es de fiar.
                        Text(
                            text = stringResource(R.string.comparison_stale, item.ageLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = item.price.toLocalPriceAndSimbol(),//"\$ ${String.format(Locale.getDefault(), \"%.2f\", item.price)}"
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Black,
                        color = if (isCheapest) Color(0xFF2E7D32) else MaterialTheme.colorScheme.primary
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.History,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (isCheapest) Color(0xFF2E7D32) else MaterialTheme.colorScheme.secondary
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.comparison_view_history),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isCheapest) Color(0xFF2E7D32) else MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }
    }
}
