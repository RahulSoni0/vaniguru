plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.vaniguru.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vaniguru.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-demo"

        // LiteRT-LM ships only these two; keeping Sherpa's 32-bit libraries would add ~60 MB
        // to the APK for devices that cannot run the language model anyway.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            // Opt-in retrieval eval (docs/KRD.md §11): -Pvaniguru.retrievalEval[=<pack path>]
            if (project.hasProperty("vaniguru.retrievalEval")) {
                val given = project.property("vaniguru.retrievalEval").toString()
                val pack = given.takeIf { it.endsWith(".db") }
                    ?: "${System.getProperty("user.home")}/vaniguru-models/ncert/ncert_pack.db"
                test.systemProperty("vaniguru.pack", pack)
                test.systemProperty("vaniguru.retrievalQuestions", rootProject.file("tools/eval/retrieval.jsonl").absolutePath)
                test.outputs.upToDateWhen { false }
                test.testLogging.showStandardStreams = true
            }
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    jvmToolchain(17)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.coroutines.android)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.litertlm.android)

    // Sherpa-ONNX 2.0.3 (Apache-2.0): no Maven artifact exists for Android, so the release AAR
    // is pinned by file name and SHA-256 and fetched by scripts/fetch_sherpa.sh (docs/KRD.md §12).
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Host-side retrieval eval only (RetrievalEvalTest); never on the app classpath.
    testImplementation(libs.sqlite.jdbc)
}
