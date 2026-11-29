import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "bao.omk"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "bao.omk"
        minSdk = 31
        targetSdk = 37
        versionCode = 3
        versionName = "1.1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Debug 包用 AGP 默认的 debug 签名（本机 ~/.android/debug.keystore）；
    // Release 包用项目自己的正式签名，密钥信息放在 keystore.properties（已 gitignore）。
    val keystoreProps = rootProject.file("keystore.properties")
    val releaseSigning = if (keystoreProps.exists()) {
        val props = Properties().apply { keystoreProps.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = rootProject.file(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        signingConfigs.getByName("release")
    } else {
        null
    }

    buildTypes {
        release {
            // 没有正式签名就直接失败，避免误用 debug key 发出"正式包"
            signingConfig = releaseSigning
                ?: error("缺少 keystore.properties，无法为 Release 签名。参见 README「正式签名」一节")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            buildConfigField("boolean", "DEBUG_LOG", "false")
        }
        debug {
            // 测试包沿用 AGP 默认 debug 签名；日志只在 Debug 包里输出
            buildConfigField("boolean", "DEBUG_LOG", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.material:material-icons-core")
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // LSPosed 运行期提供，编译期仅做引用
    compileOnly("de.robv.android.xposed:api:82")
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// 产物统一命名：dist/BaoInstall-v<版本号>-<Debug|Release>.apk
// 全程用字符串/File，避免闭包捕获脚本对象（configuration cache 不允许）
val apkVersionName = "1.1.1"
val distPath = rootProject.projectDir.absolutePath + "/dist"

listOf("Debug" to "debug", "Release" to "release").forEach { (suffix, variantDir) ->
    val copyTask = "dist$suffix"
    val targetName = "BaoInstall-v$apkVersionName-$suffix.apk"
    tasks.register<Copy>(copyTask) {
        group = "distribution"
        description = "把 $suffix 包复制成 $targetName"
        from(layout.buildDirectory.dir("outputs/apk/$variantDir"))
        include("*.apk")
        into(distPath)
        rename("app-$variantDir\\.apk", targetName)
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    tasks.matching { it.name == "assemble$suffix" }.configureEach {
        finalizedBy(copyTask)
    }
}
