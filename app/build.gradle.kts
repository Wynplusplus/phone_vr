import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing is optional: without keystore.properties only debug builds are signed.
val keystoreFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) }
}

val abis = (findProperty("abis") as String? ?: "arm64-v8a").split(",")

android {
    namespace = "org.novavr.app"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "org.shineview.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 10
        versionName = "1.9.0"

        // Phones are arm64-v8a. For the emulator: -Pabis=x86_64
        ndk {
            abiFilters += abis
        }
    }

    signingConfigs {
        if (keystoreFile.exists()) create("release") {
            storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
            storePassword = keystoreProperties.getProperty("storePassword")
            keyAlias = keystoreProperties.getProperty("keyAlias")
            keyPassword = keystoreProperties.getProperty("keyPassword")
        }
    }

    // "full" also carries Lemuroid; run tools/fetch-apps.sh first.
    flavorDimensions += "apps"
    productFlavors {
        create("standard") {
            dimension = "apps"
            isDefault = true
        }
        create("full") {
            dimension = "apps"
            versionNameSuffix = "-full"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")

            isMinifyEnabled = true
            isShrinkResources = true

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // NewPipe Extractor below Android 13
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    // Keep APKs reproducible (no Google-encrypted dependency metadata).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        // The emulator opens its cores as files; this also makes the APK smaller.
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    testOptions {
        // Lets plain JVM tests touch android.* constants.
        unitTests.isReturnDefaultValues = true
    }
}

// Never build an incomplete "full" APK by accident.
val includedApps = listOf(file("src/full/assets/apps/com.swordfish.lemuroid.apk"))
tasks.matching { it.name == "preFullDebugBuild" || it.name == "preFullReleaseBuild" }.configureEach {
    doFirst { check(includedApps.all(File::exists)) { "Run tools/fetch-apps.sh first" } }
}

val nativeFiles = listOf(
    "fceumm", "mednafen_supafaust", "mupen64plus_next_gles3", "gambatte", "mgba", "blastem", "pcsx_rearmed", "mednafen_pce_fast", "stella",
).flatMap { core -> abis.map { file("src/main/jniLibs/$it/lib${core}_libretro_android.so") } } +
    listOf("proot", "proot-loader", "talloc", "android-shmem", "termux-bootstrap").flatMap { lib -> abis.map { file("src/main/jniLibs/$it/lib$lib.so") } }
tasks.matching { it.name == "preBuild" }.configureEach {
    doFirst { check(nativeFiles.all(File::exists)) { "Run tools/fetch-cores.sh and tools/fetch-terminal.sh first" } }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(project(":cardboard"))

    // Optional Shizuku integration.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // YouTube: NewPipe's extractor + Media3 playback.
    implementation(libs.newpipe.extractor)
    implementation(libs.okhttp)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)

    // Built-in emulator (libretro cores: tools/fetch-cores.sh) and terminal.
    implementation(libs.libretrodroid)
    implementation(libs.termux.terminal)

    // Raspberry Pi screen, over SSH.
    implementation(libs.jsch)

    coreLibraryDesugaring(libs.desugar)

    testImplementation(libs.junit)
}

