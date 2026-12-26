import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 正式版的签名密钥不在仓库里。没有它也能构建调试版：gradlew assembleDebug
val keystore = rootProject.file("keystore.properties")

android {
    namespace = "app.tickethelper"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.tickethelper"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.1"
    }
    buildFeatures.compose = true

    if (keystore.exists()) {
        val saved = Properties().apply { keystore.reader().use(::load) }
        signingConfigs.create("release") {
            storeFile = rootProject.file(saved.getProperty("storeFile"))
            storePassword = saved.getProperty("storePassword")
            keyAlias = saved.getProperty("keyAlias")
            keyPassword = storePassword
        }
    }
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        signingConfig = signingConfigs.findByName("release")
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")

    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
