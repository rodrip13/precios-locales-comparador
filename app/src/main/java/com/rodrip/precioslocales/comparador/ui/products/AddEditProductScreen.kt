package com.rodrip.precioslocales.comparador.ui.products

import android.Manifest
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import com.rodrip.precioslocales.comparador.BuildConfig
import com.rodrip.precioslocales.comparador.ui.components.BarcodeScannerView
import com.rodrip.precioslocales.comparador.data.local.entity.displayImageUrl
import com.rodrip.precioslocales.comparador.data.util.ImageCompressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.*

private const val TAG = "AddEditProduct"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditProductScreen(
    viewModel: ProductViewModel,
    initialStoreId: Long?,
    productId: Long?,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var name by rememberSaveable { mutableStateOf("") }
    var barcode by rememberSaveable { mutableStateOf("") }
    var weightQuantity by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    // Error visible en el campo de precio (no es un fallo silencioso).
    var priceError by rememberSaveable { mutableStateOf<String?>(null) }
    // El usuario editó el precio a mano: no se sobreescribe al cambiar de local.
    var priceTouched by rememberSaveable { mutableStateOf(false) }
    
    // photoUri guarda SOLO rutas locales de imagen: nunca una URL de la nube.
    var photoUri by rememberSaveable { mutableStateOf<String?>(null) }
    var tempPhotoUri by rememberSaveable { mutableStateOf<String?>(null) }
    // Foto en la nube (Cloudinary): se usa solo si no hay foto local.
    var remotePhotoUrl by rememberSaveable { mutableStateOf<String?>(null) }
    // remoteId del producto en la nube: se preserva al guardar.
    var remoteId by rememberSaveable { mutableStateOf<String?>(null) }
    
    var showPhotoOptions by rememberSaveable { mutableStateOf(false) }
    var isProcessingImage by rememberSaveable { mutableStateOf(false) }
    
    var showScanner by rememberSaveable { mutableStateOf(false) }
    val isEdit = productId != null

    val stores by viewModel.stores.collectAsStateWithLifecycle()
    var selectedStoreId by rememberSaveable { mutableStateOf(initialStoreId) }
    var expandedStoreMenu by rememberSaveable { mutableStateOf(false) }

    val scannedProductState by viewModel.scannedProductState.collectAsStateWithLifecycle()
    val nameSuggestions by viewModel.nameSuggestions.collectAsStateWithLifecycle()
    val nameSuggestionsOffline by viewModel.nameSuggestionsOffline.collectAsStateWithLifecycle()
    val selectedNameSuggestion by viewModel.selectedNameSuggestion.collectAsStateWithLifecycle()

    // Misma prioridad que Producto.displayImageUrl: primero la foto local, si no la remota.
    val displayPhoto: String? = photoUri ?: remotePhotoUrl

    // Estado del dropdown de autocompletado por nombre
    var showNameSuggestions by rememberSaveable { mutableStateOf(false) }
    // Flag para saber si los datos fueron cargados desde una sugerencia remota
    var suggestionLoadedFromRemote by rememberSaveable { mutableStateOf(false) }

    // ML Kit Subject Segmentation está en beta: en release no se usa (el flag
    // BuildConfig.ENABLE_SUBJECT_SEGMENTATION viene en false). En debug se
    // recortan automáticamente las fotos de producto.
    val segmenter = remember {
        if (!BuildConfig.ENABLE_SUBJECT_SEGMENTATION) {
            null
        } else {
            val options = SubjectSegmenterOptions.Builder()
                .enableForegroundBitmap()
                .build()
            SubjectSegmentation.getClient(options)
        }
    }

    // Cerramos el segmentador cuando se destruye el componente
    DisposableEffect(Unit) {
        onDispose {
            segmenter?.close()
        }
    }

    LaunchedEffect(productId) {
        if (isEdit && name.isEmpty()) {
            viewModel.getProductById(productId!!).let { product ->
                if (product != null) {
                    name = product.name
                    barcode = product.barcode ?: ""
                    weightQuantity = product.weightQuantity
                    // Solo la ruta local va a photoUri; la URL de la nube va aparte.
                    photoUri = product.photoUri
                    remotePhotoUrl = product.remotePhotoUrl
                    remoteId = product.remoteId
                }
            }
        }
    }

    // Precio actual del producto en el local seleccionado: prellena el campo y
    // permite guardar sin sumar una fila repetida al historial.
    LaunchedEffect(productId, selectedStoreId) {
        if (!isEdit) return@LaunchedEffect
        val pid = productId ?: return@LaunchedEffect
        val sid = selectedStoreId ?: return@LaunchedEffect
        val lastPrice = viewModel.getLastPriceAtStore(pid, sid)
        if (!priceTouched) {
            price = lastPrice?.let { formatPriceForInput(it) } ?: ""
            priceError = null
        }
    }

    LaunchedEffect(scannedProductState) {
        scannedProductState.product?.let { product ->
            name = product.name
            weightQuantity = product.weightQuantity
            photoUri = product.photoUri
            remotePhotoUrl = product.remotePhotoUrl
            remoteId = product.remoteId
            viewModel.clearScannedProduct()
        }
    }

    // Reacciona a la selección de una sugerencia por nombre
    LaunchedEffect(selectedNameSuggestion) {
        selectedNameSuggestion?.let { product ->
            name = product.name
            barcode = product.barcode ?: barcode  // conserva barcode local si ya había uno
            weightQuantity = product.weightQuantity
            photoUri = product.photoUri
            remotePhotoUrl = product.remotePhotoUrl
            remoteId = product.remoteId
            suggestionLoadedFromRemote = product.remoteId != null
            showNameSuggestions = false
            viewModel.clearSelectedNameSuggestion()
        }
    }

    // Muestra el dropdown cuando hay sugerencias y el campo tiene foco (>=4 chars)
    LaunchedEffect(nameSuggestions) {
        showNameSuggestions = nameSuggestions.isNotEmpty()
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            showScanner = true
        }
    }

    /**
     * Deja la foto lista para guardarse: la copia a `filesDir` y, solo en
     * debug, el recorte del sujeto.
     *
     * La segmentación es opcional: ML Kit Subject Segmentation está en beta y
     * en release está apagada con `BuildConfig.ENABLE_SUBJECT_SEGMENTATION`.
     * La copia a un archivo propio no lo es. Sin ella la foto queda atada al
     * URI de la galería o al archivo temporal de la cámara, que son un permiso
     * revocable y un archivo que no sobrevive al reinicio. Por eso en release
     * no se recorta, pero la foto igual se copia.
     */
    fun processSubjectSegmentation(sourceUri: Uri) {
        // Sin segmentación (release): se copia el original y listo.
        val client = segmenter
        if (client == null) {
            // Feedback inmediato: se ve la foto original mientras se copia.
            photoUri = sourceUri.toString()
            scope.launch {
                val savedPath = ImageCompressor.copyOriginal(context, sourceUri)
                if (savedPath != null) {
                    photoUri = savedPath
                }
            }
            return
        }

        // Feedback visual inmediato: mostramos la foto original mientras la IA trabaja
        photoUri = sourceUri.toString()
        isProcessingImage = true

        scope.launch {
            // Decodificar, segmentar y comprimir van fuera del hilo principal:
            // ahí es donde se trababa la pantalla.
            val savedPath = withContext(Dispatchers.IO) {
                try {
                    val image = InputImage.fromFilePath(context, sourceUri)
                    val result = client.process(image).await()
                    val foregroundBitmap = result.foregroundBitmap
                    if (foregroundBitmap != null) {
                        ImageCompressor.saveBitmap(context, foregroundBitmap)
                    } else {
                        // Sin primer plano: guardamos el original, la foto no se pierde.
                        ImageCompressor.copyOriginal(context, sourceUri)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Falló la segmentación, se guarda el original: ${e.message}")
                    ImageCompressor.copyOriginal(context, sourceUri)
                }
            }
            if (savedPath != null) {
                photoUri = savedPath
            }
            isProcessingImage = false
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            processSubjectSegmentation(uri)
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            tempPhotoUri?.let { processSubjectSegmentation(it.toUri()) }
        }
    }

    if (showPhotoOptions) {
        AlertDialog(
            onDismissRequest = { showPhotoOptions = false },
            title = { Text("Elegir imagen") },
            text = {
                Column {
                    TextButton(onClick = {
                        showPhotoOptions = false
                        val file = File(context.cacheDir, "temp_photo_${UUID.randomUUID()}.jpg")
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                        tempPhotoUri = uri.toString()
                        takePictureLauncher.launch(uri)
                    }) { Text("Cámara") }
                    
                    TextButton(onClick = {
                        showPhotoOptions = false
                        galleryLauncher.launch("image/*")
                    }) { Text("Galería") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPhotoOptions = false }) { Text("Cancelar") }
            }
        )
    }

    if (showScanner) {
        BarcodeScannerView(
            onBarcodeScanned = { code ->
                barcode = code
                viewModel.searchProductByBarcode(code)
                showScanner = false
            },
            onDismiss = { showScanner = false }
        )
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(if (isEdit) "Editar Producto" else "Nuevo Producto") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    if (isProcessingImage) return@ExtendedFloatingActionButton
                    if (name.isBlank() || selectedStoreId == null) {
                        scope.launch {
                            snackbarHostState.showSnackbar("Completá el nombre y elegí el local comercial")
                        }
                        return@ExtendedFloatingActionButton
                    }
                    val parsedPrice = parsePriceInput(price)
                    if (parsedPrice == null || parsedPrice <= 0.0) {
                        // El error se ve en el campo de precio, no falla en silencio.
                        priceError = validatePriceInput(price)
                        return@ExtendedFloatingActionButton
                    }
                    viewModel.saveProductWithPrice(
                        storeId = selectedStoreId!!,
                        productId = productId ?: 0L,
                        barcode = barcode.takeIf { it.isNotBlank() },
                        name = name,
                        weightQuantity = weightQuantity,
                        photoUri = photoUri,
                        price = parsedPrice,
                        remoteId = remoteId,
                        remotePhotoUrl = remotePhotoUrl,
                        onError = { message ->
                            scope.launch { snackbarHostState.showSnackbar(message) }
                        },
                        onSuccess = onNavigateBack
                    )
                },
                icon = { 
                    if (isProcessingImage) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
                    } else {
                        Icon(Icons.Rounded.Save, contentDescription = null)
                    }
                },
                text = { Text(if (isProcessingImage) "Procesando..." else "Guardar") }
            )
        }
        ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (scannedProductState.source == ProductSource.REMOTE || suggestionLoadedFromRemote) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Cloud,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Datos cargados desde la nube · Solo falta el precio y el local",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            // Sin conexión no se puede saber si el producto existe: se avisa del
            // error de red en vez de decir que el producto no está (WS-5, #12).
            if (scannedProductState.source == ProductSource.OFFLINE) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.CloudOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Sin conexión: no se pudo verificar el producto en la nube",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            } else if (scannedProductState.source == ProductSource.NOT_FOUND) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.SearchOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            "Ese producto no está en el catálogo de la nube",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                onClick = {
                    if (!isProcessingImage) showPhotoOptions = true
                }
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    if (displayPhoto != null) {
                        Box(contentAlignment = Alignment.Center) {
                            AsyncImage(
                                model = displayPhoto,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize().padding(8.dp),
                                contentScale = ContentScale.Fit
                            )
                            if (isProcessingImage) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.3f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(color = Color.White)
                                }
                            }
                        }
                    } else if (isProcessingImage) {
                        CircularProgressIndicator()
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(48.dp))
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Tocar para tomar foto")
                        }
                    }
                }
            }

            ExposedDropdownMenuBox(
                expanded = expandedStoreMenu,
                onExpandedChange = { expandedStoreMenu = !expandedStoreMenu }
            ) {
                OutlinedTextField(
                    value = stores.find { it.id == selectedStoreId }?.name ?: "Seleccionar Local",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Local Comercial") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedStoreMenu) },
                    modifier = Modifier
                        .menuAnchor(type = MenuAnchorType.PrimaryNotEditable, enabled = true)
                        .fillMaxWidth(),
                    colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors()
                )
                ExposedDropdownMenu(
                    expanded = expandedStoreMenu,
                    onDismissRequest = { expandedStoreMenu = false }
                ) {
                    stores.forEach { store ->
                        DropdownMenuItem(
                            text = { Text(store.name) },
                            onClick = {
                                selectedStoreId = store.id
                                expandedStoreMenu = false
                            }
                        )
                    }
                }
            }

            // ── Autocompletado de nombre ──────────────────────────────────────
            if (nameSuggestionsOffline) {
                Text(
                    "Sin conexión: se muestran solo los productos guardados en el teléfono",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ExposedDropdownMenuBox(
                expanded = showNameSuggestions && nameSuggestions.isNotEmpty(),
                onExpandedChange = { /* controlado por la query */ }
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { value ->
                        name = value
                        suggestionLoadedFromRemote = false
                        viewModel.onNameQueryChanged(value)
                        if (value.length < 4) showNameSuggestions = false
                    },
                    label = { Text("Nombre del Producto") },
                    modifier = Modifier
                        .menuAnchor(type = MenuAnchorType.PrimaryEditable, enabled = true)
                        .fillMaxWidth(),
                    singleLine = true,
                    trailingIcon = {
                        if (name.length >= 4 && nameSuggestions.isNotEmpty()) {
                            ExposedDropdownMenuDefaults.TrailingIcon(
                                expanded = showNameSuggestions
                            )
                        }
                    }
                )
                ExposedDropdownMenu(
                    expanded = showNameSuggestions && nameSuggestions.isNotEmpty(),
                    onDismissRequest = { showNameSuggestions = false }
                ) {
                    nameSuggestions.forEach { product ->
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    // Miniatura del producto
                                    val imageModel = product.displayImageUrl
                                    if (imageModel != null) {
                                        AsyncImage(
                                            model = imageModel,
                                            contentDescription = null,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(6.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Rounded.PhotoCamera,
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Column {
                                        Text(
                                            product.name,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        if (product.weightQuantity.isNotBlank()) {
                                            Text(
                                                product.weightQuantity,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (product.remoteId != null) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Cloud,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(10.dp),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                                Text(
                                                    "Nube",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                            onClick = {
                                viewModel.selectNameSuggestion(product)
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = barcode,
                    onValueChange = { barcode = it },
                    label = { Text("Código de Barras") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                IconButton(onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) }) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Escanear")
                }
            }

            OutlinedTextField(
                value = weightQuantity,
                onValueChange = { weightQuantity = it },
                label = { Text("Peso / Cantidad (ej: 1kg, 500ml)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            OutlinedTextField(
                value = price,
                onValueChange = { value ->
                    price = value
                    priceTouched = true
                    priceError = validatePriceInput(value)
                },
                label = { Text("Precio actual") },
                isError = priceError != null,
                supportingText = {
                    if (priceError != null) {
                        Text(priceError!!)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                prefix = { Text("$ ") }
            )
        }
    }
}

// ── Normalización y validación del precio ─────────────────────────────────────

/**
 * Normaliza lo que escribe el usuario en el campo de precio.
 * Acepta coma y punto como separador decimal y descarta los separadores de miles:
 *
 *   "1,50"     -> 1.5        "1.500,50" -> 1500.5
 *   "1500.50"  -> 1500.5     "1.500"    -> 1500
 *
 * Convención: la coma es el separador decimal (es lo que pone el teclado en
 * es-UY) y el punto es de miles, salvo que le sigan menos de 3 dígitos
 * ("1500.50" -> 1500.5). Si aparecen los dos, el último es el decimal.
 *
 * Devuelve null si el texto no representa un número.
 */
internal fun parsePriceInput(raw: String): Double? {
    val trimmed = raw.trim()
    if (trimmed.startsWith("-")) return null

    // Nos quedamos solo con dígitos y separadores: "$ 1.500,50" -> "1.500,50"
    val cleaned = trimmed.filter { it.isDigit() || it == ',' || it == '.' }
    if (cleaned.isEmpty()) return null

    val lastComma = cleaned.lastIndexOf(',')
    val lastDot = cleaned.lastIndexOf('.')

    val normalized = when {
        // Hay los dos separadores: el último que aparece es el decimal y
        // el otro es el de miles, que se descarta.
        lastComma >= 0 && lastDot >= 0 ->
            if (lastComma > lastDot) cleaned.replace(".", "").replace(',', '.')
            else cleaned.replace(",", "")

        // Solo coma: el último es el decimal (teclado es-UY); si hay varias,
        // las anteriores son de miles ("1,500,00" -> 1500).
        lastComma >= 0 -> when {
            cleaned.count { it == ',' } > 1 ->
                cleaned.substring(0, lastComma).replace(",", "") +
                    cleaned.substring(lastComma).replace(",", ".")
            else -> cleaned.replace(",", ".")
        }

        // Solo punto: de miles si se repite o si le siguen 3 dígitos ("1.500" -> 1500).
        lastDot >= 0 -> when {
            cleaned.count { it == '.' } > 1 -> cleaned.replace(".", "")
            cleaned.length - lastDot - 1 == 3 -> cleaned.replace(".", "")
            else -> cleaned
        }

        else -> cleaned
    }

    return normalized.toDoubleOrNull()
}

/** Mensaje de error del campo de precio (null cuando el valor es válido). */
internal fun validatePriceInput(raw: String): String? {
    if (raw.isBlank()) return "Ingresá el precio"
    val parsed = parsePriceInput(raw) ?: return "Precio inválido. Ej: 1.500,50"
    return if (parsed <= 0.0) "El precio debe ser mayor a 0" else null
}

/** Muestra el precio con el formato local (1.500,50). */
private fun formatPriceForInput(value: Double): String =
    String.format(Locale("es", "UY"), "%.2f", value)