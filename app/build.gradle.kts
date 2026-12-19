plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.negm.assistant"
    compileSdk = 34
    defaultConfig { applicationId = "com.negm.assistant"; minSdk = 26; targetSdk = 34; versionCode = 5; versionName = "0.5-default-engine" }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.20"); implementation("androidx.core:core:1.13.1") }
