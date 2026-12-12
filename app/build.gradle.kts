plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.deepthink.android"
    compileSdk = 35

    // 镜像里只下了 35.0.0，不指定的话 AGP 会去找默认的 34.0.0
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.deepthink.android"
        minSdk = 24
        targetSdk = 35
        versionCode = 19
        versionName = "1.7.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 用 debug 签名，方便直接安装到手机上体验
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

    testOptions {
        // SystemClock 等安卓 API 在纯 JVM 测试里返回默认值
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // org.json 在真机上由系统提供；单元测试里由 src/test 下的小实现顶替
}
