plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.filebox"
    // compileSdk 37.2：液态玻璃库 io.github.kyant0:backdrop 2.0.2 的硬要求
    // （aar-metadata: minCompileSdk=37, minCompileMinorSdk=2）
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.example.filebox"
        minSdk = 29
        // 保持 34：targetSdk 提升会强制 edge-to-edge 等行为变更，本版本只做 UI 玻璃化，不掺行为变更
        targetSdk = 34
        versionCode = 66
        versionName = "1.40.1"
        // 只打 ARM（真机都是 arm64/armeabi；x86 是模拟器架构，白占体积）
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // 发布签名：keystore 与口令不入库。
    // 本地构建在 ~/.gradle/gradle.properties（仓库外）配置 FILEBOX_KEYSTORE_PATH /
    // FILEBOX_STORE_PASSWORD / FILEBOX_KEY_ALIAS / FILEBOX_KEY_PASSWORD；
    // 开源克隆没有 keystore 时不注册 release 签名：debug 用系统 debug 签名、release 产出 unsigned，开箱可构建。
    val releaseKeystore = providers.gradleProperty("FILEBOX_KEYSTORE_PATH")
        .orElse(providers.environmentVariable("FILEBOX_KEYSTORE_PATH"))
        .orElse("release.keystore")
        .map { file(it) }
        .get()
    val hasReleaseKeystore = releaseKeystore.exists()

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = providers.gradleProperty("FILEBOX_STORE_PASSWORD")
                    .orElse(providers.environmentVariable("FILEBOX_STORE_PASSWORD"))
                    .get()
                keyAlias = providers.gradleProperty("FILEBOX_KEY_ALIAS")
                    .orElse(providers.environmentVariable("FILEBOX_KEY_ALIAS"))
                    .get()
                keyPassword = providers.gradleProperty("FILEBOX_KEY_PASSWORD")
                    .orElse(providers.environmentVariable("FILEBOX_KEY_PASSWORD"))
                    .get()
            }
        }
    }

    buildTypes {
        debug {
            if (hasReleaseKeystore) signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseKeystore) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    // Compose（AGP 9.2.1 / Kotlin 2.4.10 已验证可用）
    // BOM 2026.12.00 → Compose 1.13.1：backdrop 2.0.2 依赖 Compose 1.13，必须跟上
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    // 官方图标：只加 core（常用图标，含 Icons.Filled.Search），
    // 不加 material-icons-extended（几千个图标、纯占 DEX 体积）
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.0")

    // 液态玻璃（Kyant0 Backdrop，Apache 2.0）
    // 2.0.2：Compose Multiplatform 化后的最新版；SDF/uneven 圆角修复 + extended sRGB
    implementation("io.github.kyant0:backdrop:2.0.2")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.0")

    // 原有依赖保持不变
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.google.android.material:material:1.11.0")

    // 7z 压缩/解压（纯 Java，无 Native）
    // commons-compress 提供 SevenZ/Zip 容器读写；xz 提供 7z 用的 LZMA2 编码器（缺它 7z 只能存储不压缩）
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")

    // 远程文件管理 v1（FTP / SFTP / WebDAV）
    implementation("commons-net:commons-net:3.11.1")
    implementation("com.github.mwiede:jsch:0.2.21")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 单测：ProgressSink / PasteOps 都是纯 java.*，不需要 Robolectric
    testImplementation("junit:junit:4.13.2")
}
