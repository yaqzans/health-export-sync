plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing comes only from environment variables (set in CI), never from files in the repo.
val releaseKeystorePath: String? = System.getenv("HES_KEYSTORE_PATH")
val releaseKeystorePassword: String? = System.getenv("HES_KEYSTORE_PASSWORD")
val releaseKeyAlias: String? = System.getenv("HES_KEY_ALIAS")
val releaseKeyPassword: String? = System.getenv("HES_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseKeystorePath, releaseKeystorePassword, releaseKeyAlias, releaseKeyPassword
).all { !it.isNullOrBlank() }

android {
    namespace = "com.healthexport.sync"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.healthexport.sync"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "2.0.1"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.health.connect.client.feature.ExperimentalFeatureAvailabilityApi"
        )
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(layout.buildDirectory.dir("generated/engineAssets"))
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true // code under test may write to the Android log
        unitTests.all {
            it.systemProperty("repoRoot", rootDir.absolutePath)
            it.maxHeapSize = "2g"
        }
    }
}

// The phone runs the sheet's own summary code: ship engine/*.js and Code.gs as assets (single source of truth).
val copyEngineAssets = tasks.register<Copy>("copyEngineAssets") {
    from(rootProject.file("engine")) { include("sheet-mock.js", "phone.js") }
    from(rootProject.file("google-apps-script/Code.gs"))
    into(layout.buildDirectory.dir("generated/engineAssets/engine"))
}
tasks.named("preBuild") { dependsOn(copyEngineAssets) }

// Unit tests run the real QuickJS engine on the desktop JVM build of the same library.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "io.github.dokar3", module = "quickjs-kt-android")
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.health.connect:connect-client:1.1.0-alpha11")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Google sign-in (Identity Services AuthorizationClient) and Task.await()
    implementation("com.google.android.gms:play-services-auth:21.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    // QuickJS: 1.0.0-alpha13 is the last build made with Kotlin 2.0 (newer ones need Kotlin 2.3+)
    implementation("io.github.dokar3:quickjs-kt-android:1.0.0-alpha13")

    testImplementation("junit:junit:4.13.2")
    testImplementation("io.github.dokar3:quickjs-kt-jvm:1.0.0-alpha13")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
}
