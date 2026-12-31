import java.util.Base64
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// -Papp.file=… builds another app from the same code, for example with another name or other networks
val appFile = rootProject.file(providers.gradleProperty("app.file").orNull ?: "app.properties")
fun load(vararg files: File) = Properties().apply { for (file in files) file.inputStream().use { load(it) } }
val app = load(rootProject.file("runtime.properties"), rootProject.file("app.properties"), appFile)
fun app(key: String): String = app.getProperty(key) ?: error("${appFile.name}: $key is missing")
val networks = app("app.networks").split(" ").map { id ->
    val file = rootProject.file("networks/$id.properties")
    val network = load(file)
    for (key in listOf("name", "network", "haveno.appName", "daemon.version")) requireNotNull(network.getProperty(key)) { "${file.name}: $key is missing, run tools/network.py set" }
    // with the public key of the network, only daemons it signed are accepted as updates
    val key = rootProject.file("networks/$id.asc").takeIf { it.exists() }?.readBytes()?.let { "\nkey=" + Base64.getEncoder().encodeToString(it) }.orEmpty()
    // read by Network.read
    "id=$id\n" + file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.joinToString("\n") + key
}
/** Made by `tools/network.py key`. Without it release builds are not signed. */
val signing = rootProject.file("signing.properties").takeIf { it.exists() }?.let { load(it) }
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

android {
    namespace = "haveno.mobile.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = app("app.id")
        minSdk = 29
        // proot runs the daemon out of the app's data directory; higher targets are untested with that
        targetSdk = 35
        versionCode = app("app.build").toInt()
        versionName = "0.2.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resValue("string", "app_name", app("app.name"))
        buildConfigField("String", "APP_LINK", quoted(app("app.link")))
        buildConfigField("String[]", "NETWORKS", networks.joinToString(", ", "{ ", " }", transform = ::quoted))
        // the network of an app that knew only one before it got the list; its data stays where it was
        buildConfigField("String", "FIRST_NETWORK", quoted(app.getProperty("app.firstNetwork").orEmpty()))
        buildConfigField("String", "DAEMON_SUPPORTED", quoted(app("daemon.supported")))
        buildConfigField("int", "INTERFACE", app("app.interface"))
        buildConfigField("String", "APPROVALS", quoted(app("app.approvals")))
        // abi|url|bytes|sha256
        val rootfs = listOf("arm64-v8a", "x86_64").map { abi -> quoted(listOf(abi, app("rootfs.$abi.url"), app("rootfs.$abi.bytes"), app("rootfs.$abi.sha256")).joinToString("|")) }
        buildConfigField("String[]", "ROOTFS", rootfs.joinToString(", ", "{ ", " }"))
        buildConfigField("int", "PORT_OFFSET", "0")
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
        debug {
            applicationIdSuffix = ".debug"
            // so that it can run next to the released app
            buildConfigField("int", "PORT_OFFSET", "40")
        }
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
        resources { excludes += setOf("META-INF/versions/**", "META-INF/{AL2.0,LGPL2.1,LICENSE*,NOTICE*,DEPENDENCIES,INDEX.LIST}", "**/*.proto") }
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
    // the Tor that leads to Haveno on a computer, the same build that Orbot uses
    implementation(libs.tor)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
