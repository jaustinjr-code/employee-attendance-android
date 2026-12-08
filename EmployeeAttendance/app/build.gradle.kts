plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    kotlin("plugin.serialization") version "2.0.21"
}

android {
    namespace = "com.jaustinjr.employeeattendance"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.jaustinjr.employeeattendance"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        // java.time on minSdk 24; reporting does all of its calendar math with it.
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        // BuildConfig.DEBUG gates the developer-settings entry point; see devtools/README in
        // docs/features/developer-settings.md.
        buildConfig = true
    }
    testOptions {
        unitTests {
            // Let android.util.Log and other framework stubs return defaults instead of throwing,
            // so pure-JVM tests can exercise code paths that log.
            isReturnDefaultValues = true
        }
        // Screenshot comparisons are pixel-exact within a small tolerance, so a half-finished
        // ripple or fade would read as a regression. Also removes a common source of flake from
        // the behavioural instrumentation tests.
        animationsDisabled = true
    }
}

// BackupRulesTest reads AndroidManifest.xml and res/xml/*.xml straight off the filesystem. Those
// aren't inputs of the unit-test task by default, so weakening a backup rule without touching any
// .kt file would leave the task UP-TO-DATE and the guard unrun. Declare them explicitly.
tasks.withType<Test>().configureEach {
    inputs.dir(layout.projectDirectory.dir("src/main/res/xml"))
        .withPropertyName("backupRuleResources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(layout.projectDirectory.file("src/main/AndroidManifest.xml"))
        .withPropertyName("mainManifest")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // SplashTimingTest reads the splash theme's icon duration off the filesystem.
    inputs.file(layout.projectDirectory.file("src/main/res/values/themes.xml"))
        .withPropertyName("splashTheme")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // LegalDocumentTest reads the shipped legal text off the filesystem for the same reason.
    inputs.dir(layout.projectDirectory.dir("src/main/assets/legal"))
        .withPropertyName("legalDocuments")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.location)
    implementation(libs.vico.compose)
    implementation(libs.vico.compose.m3)
    implementation(libs.androidx.work.runtime.ktx)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    // Navigation
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    androidTestImplementation(libs.androidx.navigation.testing)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.work.testing)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}