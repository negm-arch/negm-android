plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.negm.assistant"
    compileSdk = 34
    defaultConfig { applicationId = "com.negm.assistant"; minSdk = 26; targetSdk = 34; versionCode = 1; versionName = "0.1-prototype" }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.20") }
