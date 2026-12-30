import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.google.gms.google.services)
    alias(libs.plugins.google.firebase.crashlytics)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.goldenduck.scoring"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.goldenduck.scoring"
        minSdk = 24
        targetSdk = 35
        versionCode = 18
        versionName = "7.2"

        val onesignalRestApiKey = localProperties.getProperty("onesignal.rest.api.key") ?: ""
        buildConfigField("String", "ONESIGNAL_REST_API_KEY", "\"$onesignalRestApiKey\"")

        val geminiApiKey = localProperties.getProperty("gemini.api.key") ?: ""
        buildConfigField("String", "GEMINI_API_KEY", "\"$geminiApiKey\"")

        val groqApiKey = localProperties.getProperty("groq.api.key") ?: ""
        buildConfigField("String", "GROQ_API_KEY", "\"$groqApiKey\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        val storePath = localProperties.getProperty("store.file")
        val storePasswordProp = localProperties.getProperty("store.password")
        val keyAliasProp = localProperties.getProperty("key.alias")
        val keyPasswordProp = localProperties.getProperty("key.password")

        val keystoreFile = if (!storePath.isNullOrBlank()) file(storePath) else null

        if (keystoreFile != null && keystoreFile.exists()) {
            getByName("debug") {
                storeFile = keystoreFile
                storePassword = storePasswordProp
                keyAlias = keyAliasProp
                keyPassword = keyPasswordProp
            }
            maybeCreate("release").apply {
                storeFile = keystoreFile
                storePassword = storePasswordProp
                keyAlias = keyAliasProp
                keyPassword = keyPasswordProp
            }
        } else {
            maybeCreate("release")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            applicationVariants.all {
                val variant = this
                variant.outputs.all {
                    val output = this as com.android.build.gradle.internal.api.ApkVariantOutputImpl
                    output.outputFileName = "Golden_Duck_v${variant.versionName}.apk"
                }
            }
        }

        debug {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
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
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/proguard/androidx-*.pro",
                "META-INF/proguard/com-google-*.pro",
                "META-INF/proguard/kotlin-*.pro",
                "DebugProbesKt.bin"
            )
        }
    }

    lint {
        disable += listOf(
            "MissingTranslation",
            "ExtraTranslation"
        )
        abortOnError = false
    }
}

dependencies {
    // Firebase - BOM for version management
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.storage)
    implementation(libs.firebase.config)
    implementation(libs.firebase.crashlytics)
    implementation(libs.firebase.messaging)

    // OneSignal
    implementation(libs.onesignal)

    // Google AI Gemini SDK
    implementation("com.google.ai.client.generativeai:generativeai:0.9.0")

    // Room Database
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // AndroidX
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    implementation(libs.biometric)
    implementation("androidx.core:core-splashscreen:1.0.1")

    // Kotlin Standard Library & Extensions
    implementation(libs.kotlin.stdlib)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.ktx)

    // JSON & Serialization
    implementation("com.google.code.gson:gson:2.10.1")

    // UI Libraries
    implementation("com.github.jinatonic.confetti:confetti:1.1.2")
    implementation("com.github.bumptech.glide:glide:4.16.0")
    annotationProcessor("com.github.bumptech.glide:compiler:4.16.0")
    implementation("com.airbnb.android:lottie:6.3.0")
    implementation("com.facebook.shimmer:shimmer:0.5.0")
    implementation("com.github.PhilJay:MPAndroidChart:v3.1.0")

    // Markwon Markdown & Table Rendering
    val markwonVersion = "4.6.2"
    implementation("io.noties.markwon:core:$markwonVersion")
    implementation("io.noties.markwon:ext-tables:$markwonVersion")
    implementation("io.noties.markwon:ext-strikethrough:$markwonVersion")
    implementation("io.noties.markwon:html:$markwonVersion")

    // Testing
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}
