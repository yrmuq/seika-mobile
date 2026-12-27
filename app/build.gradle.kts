plugins {
    id("com.android.application") version "9.2.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21"
    id("com.google.devtools.ksp") version "2.3.9"
}

android {
    namespace = "io.github.yrmuq.seika"
    compileSdk = 37
    defaultConfig {
        applicationId = namespace
        manifestPlaceholders["appLabel"] = "Seika"
        minSdk = 34
        targetSdk = 37
        versionCode = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toInt() ?: 1
        versionName = rootProject.file("VERSION").readText().trim()
        ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") }
    }
    flavorDimensions += "services"
    productFlavors {
        create("full") { dimension = "services" }
        create("foss") {
            dimension = "services"
            applicationIdSuffix = ".foss"
        }
    }
    buildTypes {
        create("dev") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            manifestPlaceholders["appLabel"] = "Seika dev"
            matchingFallbacks += "release"
        }
        debug {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appLabel"] = "Seika dev"
            versionNameSuffix = "-dev.local"
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].assets.srcDir("../languages")
    packaging {
        val nonRuEmojiResources = buildSet {
            for (dir in listOf("emoji_sources/description", "emoji_sources/keyword")) {
                for (c in 'a'..'z') {
                    if (c != 'r') add("$dir/${c}*.json")
                }
                for (c in 'a'..'z') {
                    if (c != 'u') add("$dir/r${c}*.json")
                }
            }
        }
        resources.excludes +=
            setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES") + nonRuEmojiResources
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("dev")) { variant ->
    val version = providers.environmentVariable("DEV_VERSION").orElse("0.0.0-dev.local")
    variant.outputs.forEach { it.versionName.set(version) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.03.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-telecom:1.0.1")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.room:room-runtime:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")
    implementation("androidx.datastore:datastore-preferences:1.2.1")
    implementation("androidx.work:work-runtime-ktx:2.11.1")
    implementation("io.coil-kt.coil3:coil-compose:3.4.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.4.0")
    implementation("com.squareup.retrofit2:retrofit:3.0.0")
    implementation("io.livekit:livekit-android:2.32.0")
    implementation("com.google.protobuf:protobuf-java:3.25.9")
    implementation("org.commonmark:commonmark:0.25.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.25.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.25.0")
    implementation("org.jsoup:jsoup:1.21.2")
    implementation("androidx.emoji2:emoji2-bundled:1.7.0")
    implementation("net.fellbaum:jemoji:2.1.0") {
        exclude(group = "tools.jackson.core")
        exclude(group = "com.fasterxml.jackson.core")
        exclude(group = "org.jspecify")
    }
    implementation("net.fellbaum:jemoji-languages:2.1.0")
    implementation("org.unifiedpush.android:connector:3.3.6")
    "fullImplementation"("com.google.firebase:firebase-messaging:25.0.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

configurations.configureEach {
    // Use one protobuf runtime for LiveKit packets and Firebase.
    exclude(group = "com.google.protobuf", module = "protobuf-javalite")
}
