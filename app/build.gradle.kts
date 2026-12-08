import java.util.Properties

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.whitebear.emby"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.whitebear.emby"
        // libmpv ships four ABIs; TVs and this handheld are arm64/armv7, so drop the emulator ones.
        ndk {
            abiFilters += listOf("armeabi-v7a")
        }
        minSdk = 26
        targetSdk = 37
        versionCode = 106
        versionName = "1.0.7"
        resourceConfigurations += listOf("zh", "en")
    }

    signingConfigs {
        create("release") {
            if (keystorePropsFile.exists()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            signingConfig = if (keystorePropsFile.exists()) signingConfigs.getByName("release") else null
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                // libass 内嵌 ASS 那一路的 keep 规则跟着源码走：ass-media 的 AssMatroskaExtractor
                // 按字段名反射读 MatroskaExtractor，名字一被 R8 改掉内嵌 ASS 就静默退回 SsaParser。
                "src/main/java/com/whitebear/emby/ui/screens/player/ass-libass-keep.pro",
            )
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

    packaging {
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        jniLibs {
            // libmpv 与 ass-kt 各自带了一份 libc++_shared.so（963KB / 850KB），同名同路径。
            // 合并时只留第一份，否则 AAR 合并这一步直接失败（或运行时两条 STL 打架）。
            //
            // 只写 lib/armeabi-v7a/... 不够：mergeXxxNativeLibs 在 abiFilters 生效之前就对
            // 每个 ABI 都做一次冲突检查，实测它先在 lib/arm64-v8a/libc++_shared.so 上报错
            // （两个 AAR 都带四套 ABI）。所以按文件名前缀收起全部 ABI 的同名 so。
            pickFirsts += "lib/armeabi-v7a/libc++_shared.so"
            pickFirsts += "**/libc++_shared.so"
        }
    }
}


dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)


    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    // SsaParser (ASS/SSA subtitles) lives in media3-extractor.
    implementation("androidx.media3:media3-extractor:1.11.1")
    // Official OkHttp DataSource: the playback HTTP stack must not be a hand-written copy.
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    // Vendored androidx.media3.decoder.ffmpeg sources annotate one static field with
    // @MonotonicNonNull; checker-qual is compile-only and is never packaged.
    compileOnly("org.checkerframework:checker-qual:3.43.0")

    // Built-in libmpv engine (native libs for arm64/armv7/x86 come with the AAR).
    implementation("dev.jdtech.mpv:libmpv:1.0.0")

    // ExoPlayer 路径上的 ASS 由 libass 渲染（替掉 media3 的 SsaParser）。
    // ass-kt = 绑定 + natives（jni/armeabi-v7a 含 libass.so / libasskt.so），
    // ass-media = Media3 胶水（AssHandler / AssRenderersFactory / AssSubtitleParserFactory / AssSubtitleView）。
    implementation("io.github.peerless2012:ass-kt:0.5.1")
    implementation("io.github.peerless2012:ass-media:0.5.1")

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // 连接页的二维码：zxing-core 只用来生成码（纯 Java，不引 Play Services）。
    // TV 端没有摄像头，解码那一半连同 CameraX 已移除。
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}