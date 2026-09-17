plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.baselineprofile)
}
android {
    namespace = "gay.ian.bookworms.baselineprofile"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    targetProjectPath = ":app"
    defaultConfig {
        minSdk = 31
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
baselineProfile { useConnectedDevices = true }
dependencies {
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.junit)
    implementation(libs.uiautomator)
    implementation(libs.benchmark)
}
