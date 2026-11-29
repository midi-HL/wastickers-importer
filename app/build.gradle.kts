import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val projectProperties = Properties().apply {
    rootProject.file("gradle.properties").inputStream().use { load(it) }
}
val appVersionName = (project.findProperty("VERSION_NAME") as String?)
    ?: System.getenv("VERSION_NAME")
    ?: projectProperties.getProperty("versionName")
    ?: "1.0.0"
// Fixed, reproducible versionCode derived from versionName (3.3.0 -> 30300),
// as required by F-Droid. CI may still override it explicitly via
// -PVERSION_CODE / the VERSION_CODE env var; that override wins so existing
// GitHub release builds keep their historical numbering.
val derivedVersionCode = appVersionName.split('.', '-').let { parts ->
    val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
    val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
    major * 10000 + minor * 100 + patch
}
val appVersionCode = (project.findProperty("VERSION_CODE") as String?)
    ?.toIntOrNull()
    ?: System.getenv("VERSION_CODE")?.toIntOrNull()
    ?: derivedVersionCode

// ABI splits stay enabled for the GitHub distribution, but a build that
// targets the fdroid flavor (or passes -PFDROID_BUILD=true) must produce a
// single universal APK, which is the only form F-Droid distributes.
val fdroidBuildRequested = gradle.startParameter.taskNames.any {
    it.contains("fdroid", ignoreCase = true)
} || (project.findProperty("FDROID_BUILD") as String?)?.toBoolean() == true

android {
    namespace = "io.github.midihl.wastickersimporter"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = (project.findProperty("PREVIEW_APPLICATION_ID") as String?)
            ?: "io.github.midihl.wastickersimporter"
        minSdk = 24
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "CONTENT_PROVIDER_AUTHORITY", "\"${applicationId}.stickercontentprovider\"")
        // Overridden to false by the fdroid flavor below.
        buildConfigField("boolean", "UPDATE_CHECK_ENABLED", "true")
        manifestPlaceholders["contentProviderAuthority"] = "${applicationId}.stickercontentprovider"
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DWEBP_BUILD_ANIM_UTILS=OFF",
                    "-DWEBP_BUILD_CWEBP=OFF",
                    "-DWEBP_BUILD_DWEBP=OFF",
                    "-DWEBP_BUILD_GIF2WEBP=OFF",
                    "-DWEBP_BUILD_IMG2WEBP=OFF",
                    "-DWEBP_BUILD_VWEBP=OFF",
                    "-DWEBP_BUILD_WEBPINFO=OFF",
                    "-DWEBP_BUILD_WEBPMUX=OFF",
                    "-DWEBP_BUILD_EXTRAS=OFF",
                    "-DWEBP_BUILD_LIBWEBPMUX=ON"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        // Direct GitHub distribution: ABI splits + in-app update check.
        create("github") {
            dimension = "distribution"
        }
        // F-Droid distribution: single universal APK (splits are disabled
        // for fdroid builds above) and no in-app update check, since
        // F-Droid delivers updates itself.
        create("fdroid") {
            dimension = "distribution"
            buildConfigField("boolean", "UPDATE_CHECK_ENABLED", "false")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("ciRelease") {
            val keystore = System.getenv("KEYSTORE_FILE")
            if (!keystore.isNullOrBlank()) {
                storeFile = file(keystore)
                storeType = "PKCS12"
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (!System.getenv("KEYSTORE_FILE").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("ciRelease")
            }
            isMinifyEnabled = false
            isShrinkResources = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (!System.getenv("KEYSTORE_FILE").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("ciRelease")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    splits {
        abi {
            isEnable = !fdroidBuildRequested
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        disable += setOf("MissingApplicationIcon", "UnusedResources")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.3.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.airbnb.android:lottie:6.7.1")
    implementation("com.arthenica:ffmpeg-kit-min:6.0-2.LTS")
    implementation("com.github.penfeizhou.android.animation:awebpencoder:3.0.5")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
