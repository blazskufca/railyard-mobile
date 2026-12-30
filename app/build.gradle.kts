import com.android.build.api.variant.HostTestBuilder
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.blazskufca.railyard"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "dev.blazskufca.railyard"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // For installing on your own devices. A store needs a key of your own here.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // What the tests in androidTest run in. They delete every kernel, and Gradle removes the app
        // after them, so this one stands beside the app that has your kernels.
        create("e2e") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".e2e"
        }
    }
    testBuildType = "e2e"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // DisplayTest runs wland's relay in a kernel.
    sourceSets.getByName("androidTest").assets.directories += "../go/internal/guest/wland"

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

androidComponents {
    // By default only the build type that androidTest has gets unit tests.
    beforeVariants { it.hostTests[HostTestBuilder.UNIT_TEST_TYPE]?.enable = it.buildType == "debug" }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.connectbot.termlib)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.sora.editor)
    implementation(libs.sora.textmate)

    testImplementation(libs.junit)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
}
