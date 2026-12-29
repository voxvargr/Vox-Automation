plugins {
    id("com.android.application")
}

abstract class PrepareComponentMetadata : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val destination = outputDirectory.file("embedded-transport-versions.json").get().asFile
        destination.parentFile.mkdirs()
        sourceFile.get().asFile.copyTo(destination, overwrite = true)
    }
}

android {
    namespace = "dev.voxvargr.automation"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.voxvargr.automation"
        minSdk = 31
        targetSdk = 36
        versionCode = 40
        versionName = "0.10.0-alpha2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { aidl = true }
    buildTypes {
        getByName("release") {
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    sourceSets.getByName("main").assets.srcDir("../native/build/assets")
}

dependencies {
    // FOSS X.509 creation for the per-install loopback HTTPS identity, not a shared signing key.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.80")
    implementation("com.github.topjohnwu.libsu:service:6.0.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation(files("../native/build/voxnet.aar"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

val buildEmbeddedTransport by tasks.registering(Exec::class) {
    group = "build"
    description = "Build the pinned embedded Tailscale bridge from source"
    workingDir = rootProject.projectDir
    inputs.files(rootProject.fileTree("native") {
        exclude("build/**", "upstream/**", ".gopath/**")
    })
    outputs.file(rootProject.file("native/build/voxnet.aar"))
    outputs.file(rootProject.file("native/build/versions.json"))
    outputs.dir(rootProject.file("native/build/assets"))
    if (System.getProperty("os.name").startsWith("Windows")) {
        commandLine("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "native/build.ps1")
    } else {
        commandLine("bash", "native/build.sh")
    }
}
tasks.named("preBuild") { dependsOn(buildEmbeddedTransport) }

// Read the real source-built component metadata; do not maintain a second Tailscale pin.
val prepareComponentMetadata by tasks.registering(PrepareComponentMetadata::class) {
    dependsOn(buildEmbeddedTransport)
    sourceFile.set(rootProject.layout.projectDirectory.file("native/build/versions.json"))
    outputDirectory.set(layout.buildDirectory.dir("generated/component-assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareComponentMetadata,
        PrepareComponentMetadata::outputDirectory)
}
