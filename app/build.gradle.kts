plugins {
    id("com.android.application")
}

android {
    namespace = "dev.voxvargr.automation"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.voxvargr.automation"
        minSdk = 23
        targetSdk = 36
        versionCode = 4
        versionName = "0.2.2"
    }

    // Reuse the installed app's signing identity when building on another machine.
    providers.environmentVariable("VOX_SIGNING_STORE_FILE").orNull?.let { keyPath ->
        signingConfigs.getByName("debug") {
            storeFile = file(keyPath)
            storePassword = providers.environmentVariable("VOX_SIGNING_STORE_PASSWORD")
                .getOrElse("android")
            keyAlias = providers.environmentVariable("VOX_SIGNING_KEY_ALIAS")
                .getOrElse("androiddebugkey")
            keyPassword = providers.environmentVariable("VOX_SIGNING_KEY_PASSWORD")
                .getOrElse("android")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
