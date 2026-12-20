plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.mikolajq.luxadapt"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.mikolajq.luxadapt"
        minSdk = 28 // BrightnessConfiguration / BrightnessChangeEvent
        targetSdk = 36
        versionCode = 4
        versionName = "0.3.0"
    }

    // Release signing from the environment (LUXADAPT_KEYSTORE, …); without it the release APK
    // stays unsigned, as F-Droid's build server expects.
    val keystore = System.getenv("LUXADAPT_KEYSTORE")
    if (!keystore.isNullOrBlank()) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("LUXADAPT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("LUXADAPT_KEY_ALIAS")
                keyPassword = System.getenv("LUXADAPT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
            vcsInfo.include = false // reproducible builds (F-Droid)
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    dependenciesInfo {
        includeInApk = false // F-Droid: no Google-encrypted dependency blob
        includeInBundle = false
    }

    lint {
        // the app is meant to hold these via privapp-permissions or `pm grant`
        disable += listOf("ProtectedPermissions", "ObsoleteSdkInt", "OldTargetApi", "GradleDependency")
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
