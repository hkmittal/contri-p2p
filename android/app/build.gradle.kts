plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.contri"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.contri"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "0.1.1"
    }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.8" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.core:core-ktx:1.12.0")
}

// Offline guarantee: Contri talks only over SMS. Fail the build if any network
// permission reaches the final manifest (for example pulled in by a library).
tasks.matching { it.name.startsWith("process") && it.name.endsWith("MainManifest") }.configureEach {
    doLast {
        val banned = listOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.ACCESS_WIFI_STATE")
        outputs.files.asFileTree.matching { include("**/AndroidManifest.xml") }.forEach { f ->
            val text = f.readText()
            banned.filter { text.contains("\"$it\"") }.forEach {
                throw GradleException("Offline-only app: $it found in ${f.path}")
            }
        }
    }
}
