import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.devtools.ksp)
    alias(libs.plugins.google.services)
}

android {
    namespace = "com.rodrip.precioslocales.comparador"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rodrip.precioslocales.comparador"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val localProps = Properties().apply {
            val f = rootProject.file("local.properties")
            if (f.exists()) f.inputStream().use { load(it) }
        }
        buildConfigField("String", "CLOUDINARY_CLOUD_NAME",
            "\"${localProps.getProperty("CLOUDINARY_CLOUD_NAME", "YOUR_CLOUD_NAME")}\"")
        buildConfigField("String", "CLOUDINARY_UPLOAD_PRESET",
            "\"${localProps.getProperty("CLOUDINARY_UPLOAD_PRESET", "YOUR_UPLOAD_PRESET")}\"")
        // ML Kit Subject Segmentation está en beta. En release no se usa: el
        // flag se chequea antes de invocar el modelo (ver AddEditProductScreen).
        buildConfigField("boolean", "ENABLE_SUBJECT_SEGMENTATION", "false")
    }

    // ── Firma de release ──────────────────────────────────────────────────────
    // El keystore es de Rodrigo y no va al repo. Si no existe
    // `keystore.properties` (raíz del repo), el release sale SIN FIRMAR en vez
    // de fallar. Ver keystore.properties.example.
    val keystorePropertiesFile = rootProject.file("keystore.properties")
    val keystoreProperties = Properties().apply {
        if (keystorePropertiesFile.exists()) {
            keystorePropertiesFile.inputStream().use { load(it) }
        }
    }
    // Solo se firma si el keystore está completo: si falta un campo, el
    // release sale sin firmar en vez de romper la configuración del build.
    val hasReleaseKeystore = keystorePropertiesFile.exists() &&
        listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
            .all { !keystoreProperties.getProperty(it).isNullOrBlank() }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // En debug sí se usa el recorte automático de sujeto.
            buildConfigField("boolean", "ENABLE_SUBJECT_SEGMENTATION", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            buildConfigField("boolean", "ENABLE_SUBJECT_SEGMENTATION", "false")
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Robolectric necesita los recursos y los assets del módulo para poder
    // correr los tests de migración de Room (MigrationTestHelper).
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    // Los schemas exportados por Room (app/schemas) tienen que estar
    // disponibles como assets para que MigrationTestHelper los encuentre.
    // Van en el source set `debug` (y no en `test`) porque Robolectric lee los
    // assets del variant debug —mergeDebugAssets—, no los del source set de
    // tests. Asi el APK de release no los lleva.
    sourceSets {
        getByName("debug") {
            assets.srcDir("$projectDir/schemas")
        }
    }
}

// Room: exporta el schema a app/schemas/ para que los tests de migración
// (MigrationTestHelper) tengan un schema de referencia versionado.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.coil.compose)
    implementation(libs.play.services.location)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.moshi.kotlin)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.barcode.scanning)
    implementation(libs.mlkit.subject.segmentation)
    implementation(libs.kotlinx.coroutines.play.services)

    // Firebase (sin Storage — se usa Cloudinary para imágenes)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.auth)

    // Cloudinary image upload
    implementation(libs.cloudinary.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    "ksp"(libs.androidx.room.compiler)
    "ksp"(libs.moshi.kotlin.codegen)
}
