import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val tomtomApiKey: String = (System.getenv("TOMTOM_API_KEY")
    ?: localProps.getProperty("TOMTOM_API_KEY")
    ?: "").trim()

android {
    namespace = "com.sahl.maps"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sahl.maps"
        minSdk = 26
        targetSdk = 35
        versionCode = 180
        versionName = "2.80"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "DEFAULT_TOMTOM_API_KEY", "\"${tomtomApiKey.replace("\"", "")}\"")
    }

    val ks = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (ks != null) {
            create("sahl") {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASS")
                keyAlias = "sahl"
                keyPassword = System.getenv("KEYSTORE_PASS")
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (ks != null) signingConfigs.getByName("sahl") else null
        }
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = true
        error += setOf(
            "StaticFieldLeak",
            "DrawAllocation",
            "RtlHardcoded",
            "DataExtractionRules",
            "SetTextI18n",
            "HardcodedText",
            "SmallSp",
            "Overdraw",
            "UselessParent",
            "TypographyEllipsis",
            "ObsoleteSdkInt",
            "IntentFilterUniqueDataAttributes",
            "PluralsCandidate",
            "TooManyViews"
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // MapLibre Native (11.x uses OpenGL ES backend for rock-solid Phone + Android Auto VirtualDisplay rendering)
    implementation("org.maplibre.gl:android-sdk:11.8.0")

    // Android Auto (Car App Library — Navigation category)
    implementation("androidx.car.app:app:1.7.0")
    implementation("androidx.car.app:app-projected:1.7.0")

    // Optional offline-first Firebase Auth + Firestore cloud sync & Credential Manager Google Sign-In
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.json:json:20240303")

    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

// Stage SahlTV packaged Thmanyah Sans fonts at build time; installed app stays offline.
val thmanyahAssets = layout.buildDirectory.dir("generated/thmanyah/assets")
val prepareThmanyah = tasks.register<Exec>("prepareThmanyah") {
    workingDir(rootProject.projectDir)
    commandLine(
        if (System.getProperty("os.name").lowercase().contains("windows")) "python" else "python3",
        "tools/prepare_thmanyah.py",
        "--output",
        thmanyahAssets.get().asFile.absolutePath
    )
    inputs.file(rootProject.file("tools/prepare_thmanyah.py"))
    outputs.files(listOf("r", "m", "b").map { thmanyahAssets.get().file("thmanyah/$it.bin") })
}
android.sourceSets.getByName("main").assets.srcDir(thmanyahAssets)
tasks.matching { it.name == "preBuild" || it.name.matches(Regex("merge.*Assets")) }.configureEach {
    dependsOn(prepareThmanyah)
}
