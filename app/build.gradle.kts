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
        versionCode = 2
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 用本机 debug 签名，保证 release 包能直接覆盖安装当前的 debug 包。
    // 对外分发请换成自己生成的 keystore，否则任何人拿到公版 debug key 都能伪造升级包。
    signingConfigs {
        create("localRelease") {
            storeFile = File(System.getProperty("user.home"), ".android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            // 调试期用 assembleDebug，日志只在 Debug 包里输出
            buildConfigField("boolean", "DEBUG_LOG", "true")
        }
        release {
            buildConfigField("boolean", "DEBUG_LOG", "false")
            signingConfig = signingConfigs.getByName("localRelease")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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
val apkVersionName = "1.1.0"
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
