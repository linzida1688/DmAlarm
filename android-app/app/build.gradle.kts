import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.dmalarm.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dmalarm.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 7
        versionName = "1.6.0"
    }

    signingConfigs {
        create("release") {
            val storePath = keystoreProps.getProperty("storeFile")?.trim()
                ?: System.getenv("DMALARM_KEYSTORE_FILE")
                ?: "dmalarm-release.jks"
            val ksFile = file(storePath)
            val sPass = keystoreProps.getProperty("storePassword")?.trim()
                ?: System.getenv("DMALARM_STORE_PASSWORD")
            val kAlias = keystoreProps.getProperty("keyAlias")?.trim()
                ?: System.getenv("DMALARM_KEY_ALIAS")
            val kPass = keystoreProps.getProperty("keyPassword")?.trim()
                ?: System.getenv("DMALARM_KEY_PASSWORD")
            if (ksFile.exists() && !sPass.isNullOrBlank() && !kAlias.isNullOrBlank() && !kPass.isNullOrBlank()) {
                storeFile = ksFile
                storePassword = sPass
                keyAlias = kAlias
                keyPassword = kPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val releaseSign = signingConfigs.getByName("release")
            if (releaseSign.storeFile != null && releaseSign.storeFile!!.exists()) {
                signingConfig = releaseSign
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
