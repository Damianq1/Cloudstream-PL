plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("com.lagradost.cloudstream3.gradle")
}

android {
    namespace = "com.example.airouter"
    compileSdk = 34
    defaultConfig { minSdk = 21 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.lagradost:cloudstream3:pre-release")
    implementation("org.jsoup:jsoup:1.17.2")
}

cloudstream {
    language = "pl"
    description = "Universal AI-powered router provider (Gemini / OpenRouter / OpenAI)"
    authors = listOf("Damianq1")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
}
