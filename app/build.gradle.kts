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
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
            vcsInfo.include = false // reproducible builds (F-Droid)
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
