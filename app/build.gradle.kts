import java.time.LocalDate
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}

fun signingValue(key: String, vararg envKeys: String): String? =
    providers.gradleProperty(key).orNull?.takeIf { it.isNotBlank() }
        ?: envKeys.firstNotNullOfOrNull { envKey ->
            System.getenv(envKey)?.takeIf { it.isNotBlank() }
        }
        ?: localProps.getProperty(key)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("releaseStoreFile", "KEYSTORE_FILE", "RELEASE_STORE_FILE")
val releaseStorePassword = signingValue("releaseStorePassword", "KEYSTORE_PASSWORD", "RELEASE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("releaseKeyAlias", "KEY_ALIAS", "RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingValue("releaseKeyPassword", "KEY_PASSWORD", "RELEASE_KEY_PASSWORD")
val hasReleaseSigning = !releaseStoreFile.isNullOrBlank() &&
    !releaseStorePassword.isNullOrEmpty() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrEmpty()
val douyinKey = providers.gradleProperty("douyinClientKey").orNull.orEmpty()
require(douyinKey.isEmpty() || douyinKey.matches(Regex("[a-zA-Z0-9_-]{6,128}")))
val withDouyin = douyinKey.isNotEmpty()
val buildDate = LocalDate.now().toString().replace('-', '.')

android {
    namespace = "btm.m.auraplayer"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    localProps.getProperty("ndk.dir")?.takeIf { it.isNotBlank() }?.let { dir ->
        val srcProps = file("$dir/source.properties")
        if (srcProps.isFile) {
            val props = Properties().apply { srcProps.inputStream().use(::load) }
            props.getProperty("Pkg.Revision")?.takeIf { it.isNotBlank() }?.let { ndkVersion = it }
        }
    }
    sourceSets.getByName("main").kotlin.srcDir(if (withDouyin) "src/douyin/java" else "src/noDouyin/java")
    defaultConfig {
        manifestPlaceholders["douyinEnabled"] = withDouyin.toString()
        buildConfigField("String", "DOUYIN_CLIENT_KEY", "\"$douyinKey\"")
        // Optional client parameters are supplied locally. Never put server secrets in an APK.
        listOf("TING_UPDATE_CODE", "KG_SIGN_KEY", "KG_CODE", "KG_MID",
            "KG_CONCEPT_KEY", "KG_RF", "KG_AUDIO_KEY", "KW_Q36").forEach { field ->
            val value = localProps.getProperty(field).orEmpty()
            require(value.matches(Regex("[A-Za-z0-9_-]{0,128}"))) { "Invalid local setting: $field" }
            buildConfigField("String", field, "\"$value\"")
        }
        applicationId = "app.tingchuan.player"
        minSdk = 33
        targetSdk = 37
        versionCode = 1021044
        versionName = "1.4.72"
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        val updateChannelOverride = (project.findProperty("updateChannel") as String?).orEmpty().trim()
        buildConfigField("String", "UPDATE_CHANNEL", "\"$updateChannelOverride\"")
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += ""
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
    flavorDimensions += "edition"
    productFlavors {
        create("standard") { dimension = "edition"; manifestPlaceholders["displayName"] = "听川" }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        getByName("debug") { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    packaging {
        jniLibs {
            excludes += listOf(
                "**/libonnxruntime.so",
                "**/libonnxruntime4j_jni.so",
            )
        }
    }
}
dependencies {
    if (withDouyin) {
        listOf("opensdk-china-external", "opensdk-common", "openokhttp-china-external", "openpicasso-china-external").forEach {
            implementation("com.bytedance.ies.ugc.aweme:$it:0.2.0.11")
        }
    }
    implementation("io.github.dokar3:quickjs-kt-android:1.1.3")
    implementation("io.github.proify.lyricon:provider:0.1.85")
    implementation("com.github.Adonai:jaudiotagger:2.3.15")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.work:work-runtime-ktx:2.11.0")
    implementation("com.mocharealm.accompanist:lyrics-core:0.4.7")
    implementation("com.materialkolor:material-color-utilities:6.1.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.31.0")
    val miuixVersion = "0.9.5-rc03"
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-icons-symbol-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-material-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-glass-android:$miuixVersion")
    implementation("io.github.kyant0:backdrop:2.0.0")
    implementation("com.github.HaoZai000.SoftGlass:softglass:0.1.7")
    val mochiVersion = "0.3.0"
    implementation("io.github.feice11:mochi-compose:$mochiVersion") {
        exclude(group = "io.github.kyant0", module = "backdrop")
    }
    implementation("io.github.feice11:mochi-icons:$mochiVersion") {
        exclude(group = "io.github.kyant0", module = "backdrop")
    }
    implementation("io.github.kyant0:shapes:1.2.0")
    implementation("io.github.itoseo:coui:0.0.1-alpha9")
    implementation("org.jetbrains.compose.ui:ui:1.13.0-rc01")
    implementation("org.jetbrains.compose.foundation:foundation:1.13.0-rc01")
    implementation("org.jetbrains.compose.animation:animation:1.13.0-rc01")
    implementation("androidx.activity:activity-compose:1.12.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.media3:media3-exoplayer:1.9.0")
    implementation("androidx.media3:media3-session:1.9.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.0")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

