plugins { id("com.android.application") }
android {
    namespace = "io.github.local.esimh4tester"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.local.esimh4tester"
        minSdk = 33
        targetSdk = 35
        versionCode = 701
        versionName = "0.7.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
