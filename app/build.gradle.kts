plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.pixelkeys.ime"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pixelkeys.ime"
        minSdk = 24
        targetSdk = 35
        versionCode = 7
        versionName = "1.5.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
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
}

// Step 7: ML Kit's GenAI libraries (genai-prompt/genai-common 1.0.0-beta4,
// and every earlier beta) are published with Kotlin 2.2/2.3 metadata, which
// this project's Kotlin 2.0.21 compiler cannot read. The exact API surface
// used (Generation.getClient / checkStatus / download / generateContent)
// was verified against the published AAR bytecode, and all GenAI access is
// isolated in ai/GenAiPromptClient.kt behind a runtime availability check.
// This flag only relaxes the compile-time metadata version check; remove
// it once the project upgrades to Kotlin 2.2+.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.freeCompilerArgs.add("-Xskip-metadata-version-check")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    debugImplementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // Step 7: on-device AI — ML Kit Translate (offline EN<->BN) and the
    // GenAI Prompt API (Gemini Nano via AICore) behind OnDeviceAi.
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.genai.prompt)

    testImplementation(libs.junit)
}
