plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 署名鍵はリポの外に置き、環境変数で渡す。なければ release は署名されない
val keystore: String? = System.getenv("WIDGET_KEYSTORE")

android {
    namespace = "io.github.niwanowa.aiusage"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.niwanowa.aiusage"
        minSdk = 31
        targetSdk = 36
        versionCode = 3
        versionName = "1.2"
    }
    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("WIDGET_KEYSTORE_PASSWORD")
            keyAlias = "widget"
            keyPassword = storePassword
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.work:work-runtime:2.11.2")

    testImplementation("androidx.work:work-testing:2.11.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
