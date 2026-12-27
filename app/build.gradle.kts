plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-kapt")
    id("com.google.dagger.hilt.android")
}

// Required by Hilt + kapt: without it, stub generation can emit
// @error.NonExistentClass for injectable fields in androidTest sources
// ("NonExistentClass cannot be converted to Annotation").
kapt {
    correctErrorTypes = true
}

android {
    namespace = "com.advancedvirtualspace"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.advancedvirtualspace"
        minSdk = 29
        // targetSdk 27 is deliberate, not an oversight:
        //  - ART disables hidden-API enforcement process-wide for apps
        //    targeting <= 27 (documented pre-P compatibility policy), so the
        //    container engine needs no setHiddenApiExemptions call — OEM
        //    builds (ColorOS 15) reject that call with an empty exception and
        //    the engine used to report "not available" (v2.1.x bug).
        //  - Package visibility (Android 11+) also grants all-app visibility
        //    to apps targeting <= 29, so the clone picker sees everything.
        //  - Android 15 still installs targetSdk >= 24; 27 clears the bar.
        //  - The app is distributed via GitHub (sideload only), so Play
        //    targetSdk policy does not apply.
        targetSdk = 27
        versionCode = 20200
        versionName = "2.2.0"

        testInstrumentationRunner = "com.advancedvirtualspace.HiltTestRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("RELEASE_KEYSTORE_PATH")
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (System.getenv("RELEASE_KEYSTORE_PATH") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    // ABI splits are produced for release builds only. Debug builds stay as a
    // single universal APK so instrumented tests on x86_64 emulators work.
    splits {
        abi {
            val isReleaseTask = gradle.startParameter.taskNames.any {
                it.contains("Release", ignoreCase = true)
            } || System.getenv("AVS_FORCE_ABI_SPLITS") == "1"
            isEnable = isReleaseTask
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = false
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
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.3"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    lint {
        abortOnError = true
        // targetSdk 27 is a deliberate engine requirement (hidden-API
        // enforcement policy — see defaultConfig). Distribution is GitHub
        // sideloading, so the Google Play targetSdk policy does not apply.
        disable += "ExpiredTargetSdkVersion"
    }

    sourceSets {
        getByName("androidTest") {
            assets.srcDir(layout.buildDirectory.dir("generated/probeAssets"))
        }
    }
}

// Copies the probe app APK (built by :probeapp) into the androidTest assets so
// instrumented E2E tests can install it through the container engine like any
// other imported third-party APK.
val copyProbeApk by tasks.registering(Copy::class) {
    dependsOn(":probeapp:assembleDebug")
    from(project(":probeapp").layout.buildDirectory.dir("outputs/apk/debug")) {
        include("probeapp-debug.apk")
    }
    into(layout.buildDirectory.dir("generated/probeAssets"))
    rename { "probe.apk" }
}

tasks.matching {
    it.name.startsWith("merge") && it.name.endsWith("AndroidTestAssets")
}.configureEach {
    dependsOn(copyProbeApk)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.activity:activity-compose:1.8.2")

    implementation(platform("androidx.compose:compose-bom:2023.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.navigation:navigation-compose:2.7.7")

    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")

    implementation("androidx.work:work-runtime-ktx:2.9.1")

    implementation("androidx.datastore:datastore-preferences:1.1.1")

    implementation("com.google.dagger:hilt-android:2.48")
    kapt("com.google.dagger:hilt-compiler:2.48")
    implementation("androidx.hilt:hilt-work:1.1.0")
    implementation("androidx.hilt:hilt-navigation-compose:1.1.0")
    kapt("androidx.hilt:hilt-compiler:1.1.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core-ktx:1.5.0")
    testImplementation("androidx.test.ext:junit:1.1.5")
    testImplementation("androidx.room:room-testing:2.6.1")
    testImplementation("androidx.work:work-testing:2.9.1")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test:rules:1.5.0")
    androidTestImplementation("androidx.test:core-ktx:1.5.0")
    androidTestImplementation("com.google.dagger:hilt-android-testing:2.48")
    kaptAndroidTest("com.google.dagger:hilt-compiler:2.48")
    // Explicit (normally transitive): the kapt javac phase failed to resolve
    // @Inject in androidTest sources without it on this classpath.
    androidTestImplementation("javax.inject:javax.inject:1")
    androidTestImplementation("androidx.work:work-testing:2.9.1")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2023.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
