plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.redline.reprobe8.hacking"
    compileSdk = 37

    defaultConfig {
        minSdk = 31
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core:plugin-api"))
    implementation(project(":core:agent"))
    implementation(project(":core:diagnostics"))
    implementation(project(":core:llm"))
    implementation(project(":feature:network"))
    implementation(project(":feature:bluetooth"))
    implementation(project(":feature:usb"))
    implementation(project(":feature:self-diag"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    testImplementation(project(":core:nano"))
    testImplementation(libs.mlkit.genai.schema)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
