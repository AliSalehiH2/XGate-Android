import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.xgate.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.xgate.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 12
        versionName = "1.7.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("release") {
            val ksProps = Properties().apply {
                val f = file("${rootProject.projectDir}/keystore.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }
            val ksPath = System.getenv("XGATE_KS_PATH") ?: ksProps.getProperty("storeFile") ?: "xgate-release.jks"
            val ks = file("${rootProject.projectDir}/$ksPath")
            val pass = System.getenv("XGATE_KS_PASS") ?: ksProps.getProperty("storePassword")
            if (ks.exists() && !pass.isNullOrBlank()) {
                storeFile = ks
                storePassword = pass
                keyAlias = System.getenv("XGATE_KEY_ALIAS") ?: ksProps.getProperty("keyAlias") ?: "xgate"
                keyPassword = System.getenv("XGATE_KEY_PASS") ?: ksProps.getProperty("keyPassword") ?: pass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relSign = signingConfigs.getByName("release")
            if (relSign.storeFile != null) {
                signingConfig = relSign
            }
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

dependencies {
    implementation(files("libs/libv2ray.aar"))
    implementation(files("libs/hev-socks5-tunnel.aar"))

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
