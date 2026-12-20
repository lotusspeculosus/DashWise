import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.security.SecureRandom

// The server address is baked into the app at build time. It lives in local.properties
// (dashwise.serverUrl=...), which is never shared, so it isn't in the source files.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
// A test build can point somewhere else with -Pdashwise.serverUrl=… (e.g. a local PHP server).
val serverUrl: String = (findProperty("dashwise.serverUrl") as String?) ?: localProps.getProperty("dashwise.serverUrl", "")
// Token for compatibility reports / deep scans (sent as X-App-Token; same as contrib_token on the server).
val contribToken: String = (findProperty("dashwise.contribToken") as String?) ?: localProps.getProperty("dashwise.contribToken", "")
// Android Auto is off unless the build runs with -PenableAndroidAuto=true (or enableAndroidAuto=true in
// gradle.properties). Off = the car service, its receiver and metadata are not in the manifest at all.
val enableAndroidAuto: Boolean = (findProperty("enableAndroidAuto") as String?)?.trim()?.toBoolean() ?: false
// Test tools (the simulator "test car", the service 21 test card, the "test build" labels) are on for
// local debug builds (off with -PtestTools=false). The release build, which is what gets published,
// never has them.
val testTools: Boolean = (findProperty("testTools") as String?)?.trim()?.toBoolean() ?: true

// The server address and token are not stored as readable text in the APK: each is XOR-mixed with a
// random key made fresh for every build and kept as number arrays (decoded by BuiltIn.kt when used).
// This keeps them out of `strings`, scrapers and secret scanners. It is not encryption – the app has
// to decode them, and the server's domain is visible on the network anyway.
fun obscure(value: String): Pair<String, String> {
    val data = value.toByteArray(Charsets.UTF_8)
    val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val mixed = data.mapIndexed { i, b -> (b.toInt() xor key[i % key.size].toInt() xor ((i * 131 + 7) and 0xFF)) and 0xFF }
    val arr = { l: List<Int> -> "new int[]{" + l.joinToString(",") + "}" }
    return arr(mixed) to arr(key.map { it.toInt() and 0xFF })
}
val buildNumber: Int = ((System.currentTimeMillis() / 60_000L) - 29_453_760L).toInt().coerceAtLeast(2)

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.dashwise"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.dashwise"
        minSdk = 26
        targetSdk = 37
        // Every build gets a higher number (minutes since 2026-01-01 UTC), so the in-app updater
        // always sees a newly uploaded build as newer. Fits an Int until the year 6000.
        versionCode = buildNumber
        versionName = "1.2.10"
        val (urlData, urlKey) = obscure(serverUrl)
        val (tokData, tokKey) = obscure(contribToken.filter { it.isLetterOrDigit() || it == '_' })
        buildConfigField("int[]", "S1", urlData)
        buildConfigField("int[]", "S2", urlKey)
        buildConfigField("int[]", "T1", tokData)
        buildConfigField("int[]", "T2", tokKey)
        buildConfigField("boolean", "ENABLE_ANDROID_AUTO", enableAndroidAuto.toString())
        buildConfigField("boolean", "TEST_TOOLS", testTools.toString())
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // The same key as the debug builds that were published up to 1.2.9: Android only installs an
            // update signed with the key of the installed app. Debugging is off in this build.
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "TEST_TOOLS", "false")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true // Robolectric (Android Auto screen tests)
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.manifests.addStaticManifestFile(
            if (enableAndroidAuto) "src/androidAuto/AndroidManifest.xml" else "src/noAndroidAuto/AndroidManifest.xml"
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Android Auto (Car App Library): status screen + alerts on the car display
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.car.app.projected)

    // Sign in with Google (Credential Manager)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.car.app.testing)
    testImplementation(libs.robolectric)
}
