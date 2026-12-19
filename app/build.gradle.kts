import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.fredapp.watchdevtools"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fredapp.watchdevtools"
        minSdk = 30
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
    }

    androidResources {
        localeFilters += listOf("en", "fr")
    }

    val signingStoreFile = providers.environmentVariable("SIGNING_STORE_FILE").orNull
    val signingStorePassword = providers.environmentVariable("SIGNING_STORE_PASSWORD").orNull
    val signingKeyAlias = providers.environmentVariable("SIGNING_KEY_ALIAS").orNull
    val signingKeyPassword = providers.environmentVariable("SIGNING_KEY_PASSWORD").orNull
    val hasReleaseSigning =
        !signingStoreFile.isNullOrBlank() &&
                !signingStorePassword.isNullOrBlank() &&
                !signingKeyAlias.isNullOrBlank() &&
                !signingKeyPassword.isNullOrBlank()

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(signingStoreFile)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    packaging {
        resources {
            // Debug-only coroutines probes and bundled LICENSE.txt notices are not needed at runtime
            excludes += "/DebugProbesKt.bin"
            excludes += "META-INF/**/LICENSE.txt"
            excludes += "META-INF/**/LICENSE.md"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(libs.androidx.wear.tiles)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.wear.protolayout.material3)
    testImplementation(libs.junit)
}
