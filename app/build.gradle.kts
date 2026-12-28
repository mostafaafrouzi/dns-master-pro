import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

android {
    namespace = "com.afrouzi.dnsmaster"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.afrouzi.dnsmaster"
        minSdk = 24
        targetSdk = 36
        // major * 10000 + minor * 100 + patch, so that it is always above what any store has
        versionCode = 10300
        versionName = "1.3.0"
        vectorDrawables.useSupportLibrary = true
    }

    flavorDimensions += "store"
    productFlavors {
        // GitHub
        create("standard") {
            dimension = "store"
            isDefault = true
        }
        // Myket: the same app, without what the rules of Myket do not allow
        create("myket") {
            dimension = "store"
        }
        // Cafe Bazaar, where it is published as a separate app
        create("bazaar") {
            dimension = "store"
            applicationIdSuffix = ".cafebazaar"
        }
    }

    // Code and images that two of the three builds share
    for ((directory, stores) in mapOf(
        "standardAndMyket" to listOf("standard", "myket"),
        "standardAndBazaar" to listOf("standard", "bazaar")
    )) {
        for (store in stores) {
            sourceSets.getByName(store) {
                kotlin.srcDir("src/$directory/java")
                res.srcDir("src/$directory/res")
            }
        }
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
      compose = true
      aidl = false
      buildConfig = true
      shaders = false
    }

    // Lets JVM unit tests run code that logs through android.util.Log
    testOptions.unitTests.isReturnDefaultValues = true
    testOptions.unitTests.isIncludeAndroidResources = true

    packaging {
      resources {
        excludes += "/META-INF/{AL2.0,LGPL2.1}"
      }
    }
}



dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  testImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.okhttp.tls)

  // DNS over HTTPS
  "standardImplementation"(libs.okhttp)
  "myketImplementation"(libs.okhttp)

  // DataStore & Serialization
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.kotlinx.serialization.json)

  // Coroutines Android
  implementation(libs.kotlinx.coroutines.android)

  // Material Icons Extended
  implementation(libs.androidx.compose.material.icons.extended)
}

