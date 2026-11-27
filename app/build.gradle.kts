import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    id("app.cash.paparazzi")
}

// Release signing is read from a gitignored keystore.properties at the repo root (never
// committed). Without it, the release build is left unsigned (e.g. on CI without the key).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// FCM push is enabled only when google-services.json is present (gitignored). Without it the
// app still builds and runs; only push is unavailable. App DATA always lives on our server.
val useFirebasePush = file("google-services.json").exists()

android {
    namespace = "com.hamraheteyf.app"
    compileSdk = (findProperty("shotSdk") as String?)?.toInt() ?: 36   // -PshotSdk=34 only for Paparazzi screenshots (its layoutlib predates 36)

    defaultConfig {
        applicationId = "com.rasta.hamrah"   // renamed from com.hamraheteyf.app (2026-10-31)
        minSdk = 24
        targetSdk = 35
        versionCode = 10025   // 10000+ : above the 9000 "moved" stub of the old package
        versionName = "1.5.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Active backend:
        //   SERVER — the self-hosted API on tizbin (real users, persistent data).
        //   DEMO   — in-memory fake store, no network (used by unit tests / offline preview).
        buildConfigField("String", "BACKEND", "\"SERVER\"")
        buildConfigField("String", "API_BASE_URL", "\"https://proj.tizbin.org/hamrah/api/\"")
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Demo backend (SeedData, DemoAppContainer, FakeAuthRepository) compiles into debug + unit tests only;
    // release gets the stubs in src/release, so no demo credentials or seed data ship in the APK.
    sourceSets {
        getByName("debug").java.srcDir("src/demo/java")
        getByName("test").java.srcDir("src/demo/java")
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
    // Do not embed the Google Play dependency-metadata blob in the artifact.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Strip build/VCS metadata so the shipped APK carries no git revision,
            // AGP version, or per-library version markers.
            excludes += "/META-INF/version-control-info.textproto"
            excludes += "/META-INF/com/android/build/gradle/app-metadata.properties"
            excludes += "/META-INF/*.version"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)  // override biometric's old transitive fragment (ActivityResult needs >=1.3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)

    // Learning library video player (uploaded mp4s, HTTP Range streaming).
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")

    // Firebase Cloud Messaging — push transport only (no Firebase data/auth).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    debugImplementation(libs.androidx.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Apply the google-services plugin only when the config file exists (see useFirebasePush),
// so a build without google-services.json still succeeds (push simply disabled).
if (useFirebasePush) {
    apply(plugin = "com.google.gms.google-services")
}

// ── One developer signature (do not remove) ──────────────────────────────────────────────────────
// Every release APK is re-signed by /root/keys/sign-app.sh: the Hamsohbat key (the one Cafe Bazaar knows),
// via APK v3 key rotation from the key this app was first published with. Publishing an APK that skipped
// this breaks updates for every phone that already has a rotated build.
tasks.configureEach {
    if (name.startsWith("assemble") && name.endsWith("Release")) {
        doLast {
            val signer = file("/root/keys/sign-app.sh")
            val apks = fileTree(layout.buildDirectory.dir("outputs/apk")).matching { include("**/*.apk") }
                .files.filter { it.path.contains("release", ignoreCase = true) }
            if (!signer.exists()) logger.warn("sign-app.sh missing — release APKs were NOT re-signed")
            else if (apks.isNotEmpty()) project.exec { commandLine(listOf(signer.path) + apks.map { it.path }) }
        }
    }
}
