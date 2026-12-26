import java.util.Properties

// The Android app. Besides the two pure modules beside it, its only dependencies are Media3 and ML Kit. Android Gradle
// Plugin 9 compiles Kotlin itself; if this build asks for the Kotlin Android plugin instead, add
// it here and in the root file.
plugins { id("com.android.application") }

// The release this source makes: its APK is Libri-<n>.apk, its tag v<n>, its version name the same number.
// One more than the newest v* tag; set before each release is built (docs/RELEASING.md).
val releaseNumber = 105

android {
    namespace = "libri.app"
    compileSdk = 37
    // For the one C file of this project's own (src/main/cpp): the pairing's inner loops.
    ndkVersion = "29.0.14206865"
    defaultConfig {
        // The old app's id, kept so the update carries the reader's library over (docs/DATA.md).
        applicationId = "io.github.sadsnake1.libri"
        minSdk = 33        // Android 13 and up: a call newer than 33 has a version check, 13 and 14 a way of their own
        targetSdk = 37
        // Android installs an update only over a lower code, and updaters compare it. Above the old app's 1000
        // (android/version.properties) and above the 2000 that the earlier releases all carried.
        versionCode = 2000 + releaseNumber
        versionName = "$releaseNumber"
        // The name under the icon: Libri for the release; the test builds say what they are, so they are not taken for
        // today's app beside them.
        manifestPlaceholders["appLabel"] = "Libri"
        // Phones and the emulator; elsewhere the plain Kotlin does the work (FastRows).
        externalNativeBuild { ndkBuild { abiFilters("arm64-v8a", "x86_64") } }
    }
    // Release signing with the project's own key: the key named in keystore.properties
    // beside this project's settings file. Neither that file nor the key ever goes in git (.gitignore: keystore.properties,
    // *.jks, *.keystore). A release build fails without it, saying so: it no longer falls back to this PC's debug key in
    // silence. Debug and shrunk builds keep the debug key. Every Libri installed before this key was signed with the debug
    // key (certificate SHA-256 7ee465bb…cfd25a16); Android will not install a build with the new key over one of those, so
    // the move is: export the library, uninstall, install, import.
    val keystoreFile = rootProject.file("keystore.properties")
    signingConfigs {
        if (keystoreFile.exists()) {
            val keystore = Properties().apply { keystoreFile.inputStream().use { load(it) } }
            create("release") {
                keyAlias = keystore["keyAlias"] as String
                keyPassword = keystore["password"] as String
                storeFile = file(keystore["storeFile"] as String)
                storePassword = keystore["password"] as String
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Phones only, as the old app's release builds (ML Kit's native libraries for the other three ABIs are
            // 50 MB more). Debug builds keep every ABI for the emulator; -Pabis=x86_64 makes a release build for it.
            ndk { abiFilters += ((project.findProperty("abis") as String?) ?: "arm64-v8a").split(',') }
        }
        debug {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appLabel"] = "Libri debug"
        }
        // The release build, shrunk as it is, under its own id and the debug key: for checking a shrunk build on a phone
        // or the emulator before the real one is signed.
        create("shrunk") {
            initWith(getByName("release"))
            applicationIdSuffix = ".shrunk"
            manifestPlaceholders["appLabel"] = "Libri shrunk"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = false; resValues = false }
    externalNativeBuild { ndkBuild { path = file("src/main/cpp/Android.mk") } }
    // Lint runs in CI against the release build. Libri's views are the platform's: no AndroidX library but Media3 and
    // ML Kit (CONTRIBUTING.md, rule 3), so not AppCompat's (nor its drawable loader), and not core-ktx's shorthands either
    // (UseKtx asks for that library).
    // Every view is made in code, never from XML, so none needs the constructors XML would call (ViewConstructor). A
    // release is for phones (arm64-v8a), not ChromeOS's x86_64 (ChromeOsAbiSupport).
    lint {
        disable += listOf("AppCompatCustomView", "UseCompatLoadingForDrawables", "UseKtx", "ViewConstructor", "ChromeOsAbiSupport")
        // A call newer than Android 13 (minSdk) with no check stops the release build: it would end Libri on 13 and 14
        // only, which no test on a newer phone shows. AppListCallsTest guards Java 21's list calls the same way.
        fatal += "NewApi"
    }
    // The shipped fonts stay uncompressed, so the phone maps them straight from the APK.
    androidResources { noCompress += "ttf" }
    // The app's own tests (src/test) run on the computer against Android's stubs: they test what needs no phone, and
    // anything that calls into Android fails loudly rather than getting a quiet default.
    testOptions {
        unitTests.isReturnDefaultValues = false
        // A class to a process, some side by side: the longest is two minutes.
        unitTests.all { it.maxParallelForks = 3 }
    }
}

dependencies {
    implementation(project(":engine"))
    implementation(project(":core"))
    // The only two dependencies (decided 2026-11-28), at the versions today's app builds with
    // (android/app/build.gradle.kts): Media3 plays audiobooks, ML Kit translates (and tells a passage's language).
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    // Its extractor, for reading and listening at one place: an audiobook the phone's own extractor finds no sound in
    // (one with its cover kept as a picture track) is read through Media3's instead.
    implementation("androidx.media3:media3-inspector:$media3")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    // JUnit 4 for the app's own tests only, as for the engine's and core's.
    testImplementation("junit:junit:4.13.2")
}

// A release that would be packaged with no release key fails at once, saying what is missing: before, it was
// signed with the debug key in silence. Lint and compiling the release need no key.
gradle.taskGraph.whenReady {
    val packaging = Regex("^(package|bundle|assemble|install|sign)Release(Bundle)?$")
    if (!rootProject.file("keystore.properties").exists() && allTasks.any { packaging.matches(it.name) }) {
        throw GradleException(
            "A release build needs keystore.properties beside settings.gradle.kts (storeFile, keyAlias, password), " +
                "naming the release key. Debug and shrunk builds need none.",
        )
    }
}
