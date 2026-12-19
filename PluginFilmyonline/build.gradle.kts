plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("com.lagradost.cloudstream3.gradle")
}

android {
    namespace = "com.example.airouter.filmyonline"
    compileSdk = 34
    defaultConfig { minSdk = 21 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

cloudstream {
    language = "pl"
    description = "Independent plugin for filmyonline.cc"
    authors = listOf("Damianq1")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
}
