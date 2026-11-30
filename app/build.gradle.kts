plugins {
    alias(libs.plugins.baselineprofile)
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}
android {
    namespace = "gay.ian.bookworms"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "gay.ian.bookworms"
        minSdk = 31
        targetSdk = 37
        versionCode = 7
        versionName = "0.3.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // The GitHub release key. The release workflow sets these variables from repository secrets;
    // without them, release builds stay unsigned.
    val releaseKeystore = System.getenv("BOOKWORMS_RELEASE_KEYSTORE")
    val releasePassword = System.getenv("BOOKWORMS_RELEASE_KEYSTORE_PASSWORD")
    if (!releaseKeystore.isNullOrEmpty() && !releasePassword.isNullOrEmpty()) {
        signingConfigs.create("githubRelease") {
            storeFile = file(releaseKeystore)
            storeType = "pkcs12"
            storePassword = releasePassword
            // PKCS12 keystores use the store password for the key.
            keyAlias = "bookworms-release"
            keyPassword = releasePassword
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("githubRelease")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    packaging { resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}") }
    lint { abortOnError = true; checkReleaseBuilds = true }
    // Room migration tests read the exported schemas.
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

/**
 * Copies the JSON files of the owner's Git-ignored example profile, `ExampleProfile` at the repository root,
 * into the APK's `ExampleProfile/` assets. Without the folder the assets hold no profile, and the
 * app doesn't offer View example profile.
 */
abstract class ExampleProfileAssets : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val profile: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun copy() {
        val root = output.get().asFile
        root.deleteRecursively()
        root.mkdirs()
        profile.files.forEach { it.copyTo(root.resolve("ExampleProfile/${it.name}")) }
    }
}
val exampleProfileAssets = tasks.register<ExampleProfileAssets>("exampleProfileAssets") {
    profile.from(rootProject.fileTree("ExampleProfile") { include("*.json") })
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(exampleProfileAssets, ExampleProfileAssets::output)
}

// The fictional sample library that JVM and instrumented tests share.
android.sourceSets.getByName("test").kotlin.srcDir("src/sharedTest/java")
android.sourceSets.getByName("androidTest").kotlin.srcDir("src/sharedTest/java")
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

baselineProfile { automaticGenerationDuringBuild = false }

// ART compiles only hot (H) methods ahead of time. Captures mark most methods startup or
// post-startup only, so their code would run interpreted until the TV profiles it; mark them hot.
val generatedProfiles = layout.projectDirectory.dir("src/release/generated/baselineProfiles")
tasks.matching { it.name == "copyReleaseBaselineProfileIntoSrc" }.configureEach {
    doLast {
        val profile = generatedProfiles.file("baseline-prof.txt").asFile
        profile.writeText(profile.readText().replace(Regex("(?m)^(?=[SP]+L.*->)"), "H"))
    }
}

// gay.ian.bookworms.ui.Text replaces tv-material3's Text, which adds an offscreen layer to every
// label. Lint depends on this check, so every script and CI enforce it.
val checkTextImports by tasks.registering {
    group = "verification"
    description = "Fails when a Kotlin source imports androidx.tv.material3.Text."
    val sources = fileTree("src") { include("**/*.kt") }
    inputs.files(sources)
    doLast {
        val offenders = sources.filter { file ->
            file.useLines { lines -> lines.any { it == "import androidx.tv.material3.Text" } }
        }
        if (!offenders.isEmpty) {
            throw GradleException(
                "Use gay.ian.bookworms.ui.Text instead of androidx.tv.material3.Text in:\n" +
                    offenders.joinToString("\n"),
            )
        }
    }
}
tasks.named { it == "lint" }.configureEach { dependsOn(checkTextImports) }

dependencies {
    baselineProfile(project(":baselineprofile"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.tooling.preview)
    implementation(libs.compose.icons)
    implementation(libs.tv.material)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.okhttp)
    implementation(libs.coroutines)
    implementation(libs.serialization)
    // QR codes for Hardcover links: an encoder only, with no camera or Android dependencies.
    implementation(libs.zxing.core)
    implementation(libs.profileinstaller)
    debugImplementation(libs.compose.tooling)
    debugImplementation(libs.compose.test.manifest)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.okhttp.tls)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.uiautomator)
    androidTestImplementation(libs.room.testing)
    androidTestImplementation(libs.coroutines.test)
}

// Manual private preview preparation is deliberately separate from every automated test task.
tasks.register<JavaExec>("preparePrivateHardcoverFixture") {
    group = "verification"
    description = "Read Hardcover through an explicit 1Password reference into an ignored local fixture."
    dependsOn("compileDebugUnitTestSources")
    mainClass.set("gay.ian.bookworms.tools.PrivateHardcoverFixtureTool")
    workingDir(rootProject.projectDir)
    classpath = files(provider {
        val unitTest = tasks.named<Test>("testDebugUnitTest").get()
        unitTest.testClassesDirs + unitTest.classpath
    })
    notCompatibleWithConfigurationCache("Manual private fixture preparation resolves a local credential at execution time.")
}
