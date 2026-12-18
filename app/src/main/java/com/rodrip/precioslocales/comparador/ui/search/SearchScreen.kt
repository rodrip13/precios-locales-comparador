package com.rodrip.precioslocales.comparador.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import coil.compose.AsyncImage
import com.rodrip.precioslocales.comparador.R
import com.rodrip.precioslocales.comparador.data.local.entity.LocalComercial
import com.rodrip.precioslocales.comparador.data.local.entity.Producto
import com.rodrip.precioslocales.comparador.data.local.entity.displayImageUrl
import com.rodrip.precioslocales.comparador.ui.products.ProductViewModel
import com.rodrip.precioslocales.comparador.ui.stores.StoreViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** Espera antes de disparar la consulta: evita una busqueda por cada tecla. */
private const val SEARCH_DEBOUNCE_MS = 300L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    productViewModel: ProductViewModel,
    storeViewModel: StoreViewModel,
    onProductClick: (Long) -> Unit,
    onStoreClick: (Long) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var products by remember { mutableStateOf<List<Producto>>(emptyList()) }
    var stores by remember { mutableStateOf<List<LocalComercial>>(emptyList()) }
    var isSearchingProducts by remember { mutableStateOf(false) }
    var isSearchingStores by remember { mutableStateOf(false) }
    val isSearching = isSearchingProducts || isSearchingStores

    LaunchedEffect(query) {
        if (query.isBlank()) {
            products = emptyList()
            isSearchingProducts = false
            return@LaunchedEffect
        }
        // El estado de carga se activa antes del debounce: mientras hay una
        // consulta en vuelo (o esperando el debounce) no se muestra el mensaje
        // de "sin resultados".
        isSearchingProducts = true
        delay(SEARCH_DEBOUNCE_MS)
        productViewModel.searchProducts(query).collectLatest {
            products = it
            isSearchingProducts = false
        }
    }

    LaunchedEffect(query) {
        if (query.isBlank()) {
            stores = emptyList()
            isSearchingStores = false
            return@LaunchedEffect
        }
        isSearchingStores = true
        delay(SEARCH_DEBOUNCE_MS)
        storeViewModel.searchStores(query).collectLatest {
            stores = it
            isSearchingStores = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.search_placeholder)) },
                        modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        ),
                        shape = MaterialTheme.shapes.extraLarge
                    )
                }
            )
        }
    ) { padding ->
        if (query.isBlank()) {
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outline)
                    Text(stringResource(R.string.search_hint), style = MaterialTheme.typography.bodyLarge)
                }
            }
        } else if (isSearching && products.isEmpty() && stores.isEmpty()) {
            // Consulta en vuelo: todavia no se puede decir que no hay resultados.
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (products.isEmpty() && stores.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.search_no_results, query))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (isSearching) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (products.isNotEmpty()) {
                        item {
                            Text(stringResource(R.string.search_products_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        items(products) { product ->
                            SearchItem(
                                title = product.name,
                                subtitle = product.barcode ?: product.weightQuantity,
                                icon = Icons.Rounded.Inventory2,
                                imageUrl = product.displayImageUrl,
                                onClick = { onProductClick(product.id) }
                            )
                        }
                    }

                    if (stores.isNotEmpty()) {
                        item {
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.search_stores_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        items(stores) { store ->
                            SearchItem(
                                title = store.name,
                                subtitle = store.address,
                                icon = Icons.Rounded.Storefront,
                                onClick = { onStoreClick(store.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SearchItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    imageUrl: String? = null,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick, role = Role.Button),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(16.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (imageUrl != null) {
                AsyncImage(
                    model = imageUrl,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                    placeholder = rememberVectorPainter(image = icon),
                    error = rememberVectorPainter(image = icon)
                )
            } else {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}