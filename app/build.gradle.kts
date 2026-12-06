plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Número de la compilación en GitHub Actions (así la app muestra qué versión es)
val buildNum: String = System.getenv("GITHUB_RUN_NUMBER") ?: "local"

android {
    namespace = "com.ayuda.botones"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.ayuda.botones"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNum.toIntOrNull() ?: 1
        versionName = "BotonesExtra-$buildNum"
    }
    // Llave fija: así cada versión nueva se instala encima de la anterior sin desinstalar
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storeType = "pkcs12"
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Para el servicio de toques del modo avanzado (Shizuku)
    buildFeatures { aidl = true }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
