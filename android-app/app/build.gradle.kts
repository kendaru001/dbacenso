import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val keystoreProperties = Properties().apply {
    val propsFile = rootProject.file("keystore.properties")
    if (propsFile.isFile) {
        propsFile.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String =
    (keystoreProperties.getProperty(propKey) ?: System.getenv(envKey) ?: "").trim()

val releaseStoreFilePath = signingProp("storeFile", "DBACENSO_KEYSTORE_PATH")
val releaseStorePassword = signingProp("storePassword", "DBACENSO_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingProp("keyAlias", "DBACENSO_KEY_ALIAS")
val releaseKeyPassword = signingProp("keyPassword", "DBACENSO_KEY_PASSWORD")
val resolvedKeystoreFile = if (releaseStoreFilePath.isNotEmpty()) {
    val candidate = rootProject.file(releaseStoreFilePath)
    if (candidate.isFile) candidate else file(releaseStoreFilePath)
} else {
    null
}
val hasReleaseSigning = resolvedKeystoreFile != null &&
    resolvedKeystoreFile.isFile &&
    releaseStorePassword.isNotEmpty() &&
    releaseKeyAlias.isNotEmpty() &&
    releaseKeyPassword.isNotEmpty()

val releaseApiUrl = (
    providers.gradleProperty("apiUrl").orNull
        ?: System.getenv("DBACENSO_API_URL")
        ?: "https://censo.altamira.gob.mx"
    ).trim().trimEnd('/')

require(releaseApiUrl.startsWith("https://")) {
    "La URL del backend para release (-PapiUrl / DBACENSO_API_URL) debe usar HTTPS: '$releaseApiUrl'"
}

val appVersionCode = (providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1).coerceAtLeast(1)
val appVersionName = (providers.gradleProperty("versionName").orNull ?: "1.0.0").trim().ifEmpty { "1.0.0" }
val appIdSuffix = (providers.gradleProperty("appIdSuffix").orNull ?: "").trim()
val appLabel = (providers.gradleProperty("appLabel").orNull ?: "DBA Censo").trim().ifEmpty { "DBA Censo" }

android {
    namespace = "org.dbacenso.field"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.dbacenso.field"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        manifestPlaceholders["appLabel"] = appLabel

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = resolvedKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("String", "DEFAULT_API_URL", "\"http://127.0.0.1:8000\"")
        }
        release {
            if (appIdSuffix.isNotEmpty()) {
                applicationIdSuffix = appIdSuffix
            }
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("String", "DEFAULT_API_URL", "\"$releaseApiUrl\"")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)

    implementation(libs.play.services.location)
    implementation(libs.play.services.code.scanner)
    implementation(libs.jts.core)
    implementation(libs.maplibre.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
