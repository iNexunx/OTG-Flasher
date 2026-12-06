plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "nx.flash"
    compileSdk = 35

    defaultConfig {
        applicationId = "nx.flash"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val storeFileProp = System.getenv("KEYSTORE_PATH")
        ?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYSTORE_FILE")
            ?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("KEYSTORE_PATH") as? String)
            ?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("KEYSTORE_FILE") as? String)
            ?.takeIf { it.isNotBlank() }
    val storePasswordProp = System.getenv("KEYSTORE_PASSWORD")
        ?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("KEYSTORE_PASSWORD") as? String)
            ?.takeIf { it.isNotBlank() }
    val keyAliasProp = System.getenv("KEY_ALIAS")
        ?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("KEY_ALIAS") as? String)
            ?.takeIf { it.isNotBlank() }
    val keyPasswordProp = System.getenv("KEY_PASSWORD")
        ?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("KEY_PASSWORD") as? String)
            ?.takeIf { it.isNotBlank() }

    signingConfigs {
        if (
            storeFileProp != null &&
            storePasswordProp != null &&
            keyAliasProp != null
        ) {
            create("release") {
                storeFile = rootProject.file(storeFileProp)
                storeType = "PKCS12"
                storePassword = storePasswordProp
                keyAlias = keyAliasProp
                keyPassword = keyPasswordProp ?: storePasswordProp
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfigs.findByName("release")?.let {
                signingConfig = it
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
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

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
