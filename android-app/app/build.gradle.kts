import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

val updateProps = Properties().apply {
    val f = rootProject.file("update.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

val defaultUpdateUrl: String = (updateProps.getProperty("updateUrl") ?: "")
    .trim()
    .replace("\"", "\\\"")

android {
    namespace = "com.autoproduce.waterworld"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.autoproduce.waterworld"
        minSdk = 26
        targetSdk = 34
        versionCode = 18
        versionName = "6.5.0"
        buildConfigField("String", "DEFAULT_UPDATE_URL", "\"$defaultUpdateUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("release") {
            val storePath = keystoreProps.getProperty("storeFile")
            if (!storePath.isNullOrBlank()) {
                storeFile = rootProject.file(storePath)
                storePassword = keystoreProps.getProperty("storePassword", "")
                keyAlias = keystoreProps.getProperty("keyAlias", "")
                keyPassword = keystoreProps.getProperty("keyPassword", "")
            }
        }
    }

    buildTypes {
        debug {
            // Same id and key as release: a test build goes over the installed app and keeps its data and permissions.
            versionNameSuffix = "-dev"
            val releaseSign = signingConfigs.getByName("release")
            if (releaseSign.storeFile != null) signingConfig = releaseSign
        }
        release {
            isMinifyEnabled = false
            val releaseSign = signingConfigs.getByName("release")
            if (releaseSign.storeFile != null) {
                signingConfig = releaseSign
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
