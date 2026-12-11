import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 2026-12-08 M7：发布签名参数从 keystore.properties 读取。
// keystore.properties 与 .signing/ 均被 .gitignore 排除，不进仓库；缺失时 release 不签名，构建仍可继续。
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.isFile) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.realtimesalary"
    // 2026-12-11 并发构建支持：多个成员同时跑 gradle 时会争用同一个 app/build，
    // 表现为 NoSuchFileException、EOFException、R.jar 删不掉等互斥失败。
    // 用 -PbuildDirSuffix=<名字> 可把本模块构建目录改到 app/build-<名字>，各自独立。
    // 不传该参数时仍用默认的 app/build，既有命令与产物路径完全不变。
    val buildDirSuffix = (project.findProperty("buildDirSuffix") as String?)?.trim().orEmpty()
    if (buildDirSuffix.isNotEmpty()) {
        layout.buildDirectory.set(layout.projectDirectory.dir("build-$buildDirSuffix"))
    }
    // Compose BOM 2026.12.00（Compose 1.13.1）的 AAR 元数据要求 compileSdk 至少为 37.1，
    // 因此 compileSdk 主版本仍为 37，次版本取 1，与计划书 compileSdk 37 的约定不冲突。
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.realtimesalary"
        minSdk = 26
        targetSdk = 37
        versionCode = 2
        versionName = "0.2.0"
    }

    signingConfigs {
        if (keystorePropertiesFile.isFile) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        debug {
            // 2026-12-08 变更记录：debug 构建加后缀，可与 release 共存，产品包名 com.realtimesalary 不变。
            applicationIdSuffix = ".debug"
        }
        release {
            // 2026-12-08 M7：签名发布包，开启 R8 代码压缩与资源压缩。
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore)

    testImplementation(libs.junit)
}
