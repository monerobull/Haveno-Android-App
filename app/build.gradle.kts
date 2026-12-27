import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// -Pnetwork.file=… builds the app for another network, for example a test network next to the real one
val networkFile = rootProject.file(providers.gradleProperty("network.file").orNull ?: "network.properties")
val network = Properties().apply { for (file in listOf(rootProject.file("runtime.properties"), networkFile)) file.inputStream().use { load(it) } }
fun network(key: String): String = network.getProperty(key) ?: error("${networkFile.name}: $key is missing, run tools/network.py set")
/** Made by `tools/network.py key`. Without it release builds are not signed. */
val signing = rootProject.file("signing.properties").takeIf { it.exists() }?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "haveno.mobile.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = network("app.id")
        minSdk = 29
        // proot runs the daemon out of the app's data directory; higher targets are untested with that
        targetSdk = 35
        versionCode = network("app.build").toInt()
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resValue("string", "app_name", network("app.name"))
        buildConfigField("String", "APP_LINK", quoted(network("app.link")))
        buildConfigField("String", "NETWORK", quoted(network("network")))
        buildConfigField("String", "HAVENO_APP_NAME", quoted(network("haveno.appName")))
        buildConfigField("String", "DAEMON_VERSION", quoted(network("daemon.version")))
        for (kind in listOf("traditional", "crypto")) {
            val fees = network("fee.$kind").split(" ").map { it.toDouble() }
            require(fees.size == 3 && fees.all { it in 0.0..0.2 }) { "${networkFile.name}: fee.$kind must be three shares like 0.0015 0.0075 0.009" }
            buildConfigField("double[]", "FEE_${kind.uppercase()}", fees.joinToString(", ", "{ ", " }"))
        }
        // abi|url|bytes|sha256
        for (part in listOf("daemon", "rootfs")) {
            val entries = listOf("arm64-v8a", "x86_64").joinToString(", ") { abi ->
                quoted(listOf(abi, network("$part.$abi.url"), network("$part.$abi.bytes"), network("$part.$abi.sha256")).joinToString("|"))
            }
            buildConfigField("String[]", part.uppercase(), "{ $entries }")
        }
        // the daemon is only built for 64-bit
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        if (signing != null) create("release") {
            storeFile = rootProject.file(signing.getProperty("file"))
            storePassword = signing.getProperty("password"); keyAlias = signing.getProperty("alias"); keyPassword = signing.getProperty("password")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            signingConfig = signingConfigs.findByName("release")
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true; buildConfig = true; resValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    packaging {
        // proot and its loader are started as programs, so they must exist as files, unmodified
        jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" }
        resources { excludes += setOf("META-INF/{AL2.0,LGPL2.1,LICENSE*,NOTICE*,DEPENDENCIES,INDEX.LIST}", "**/*.proto") }
    }
    lint { checkReleaseBuilds = false }
}

dependencies {
    implementation(project(":core"))
    coreLibraryDesugaring(libs.desugar)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.navigation.compose)
    implementation(libs.work.runtime)
    implementation(libs.core.ktx)
    implementation(libs.biometric)
    // biometric alone brings a version too old for the activity result API; it crashes on permission requests
    implementation(libs.fragment)
    implementation(libs.coroutines.android)
    implementation(libs.zxing)
    implementation(libs.camera.camera2)
    implementation(libs.camera.view)
    implementation(libs.commons.compress)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
