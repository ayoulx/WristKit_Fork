plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val distributionNotices = tasks.register<Sync>("packageDistributionNotices") {
    from(rootProject.file("../LICENSE"), rootProject.file("../NOTICE.md"))
    into(layout.buildDirectory.dir("generated/distributionNotices/legal"))
}

android {
    namespace = "dev.wristkit"
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/distributionNotices"))
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.wristkit"
        minSdk = 28
        targetSdk = 35
        versionCode = 55
        versionName = "1.3.9"
    }

    val keystorePath = System.getenv("WRISTKIT_KEYSTORE")
    val keystorePass = System.getenv("WRISTKIT_STORE_PASS")
    val keystoreAlias = System.getenv("WRISTKIT_KEY_ALIAS")
    val hasReleaseKeystore = !keystorePath.isNullOrBlank()
        && !keystorePass.isNullOrBlank()
        && !keystoreAlias.isNullOrBlank()
        && file(keystorePath).isFile

    if (hasReleaseKeystore) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePass
                keyAlias = keystoreAlias
                keyPassword = keystorePass
            }
        }
    }

    buildTypes {
        release {
            // 这个 APK 会被注入到 SystemUI / 时钟 / 运动健康三个常驻进程里，
            // 未混淆的 Compose + Kotlin 运行时 dex 有 24 MB，既占体积也拖慢 dex2oat。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    val embeddedOnly = providers.gradleProperty("embeddedOnly").orNull == "true"
    packaging {
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
            if (embeddedOnly) {
                excludes += "META-INF/xposed/**"
            }
        }
    }
}

tasks.named("preBuild").configure { dependsOn(distributionNotices) }

dependencies {
    compileOnly(files("libs/xposed-api.jar"))
    compileOnly(files("libs/xposed-bridge-82-stub.jar"))
    implementation("top.yukonga.miuix.kmp:miuix-android:0.8.8")
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.compose.ui:ui:1.7.8")
    implementation("androidx.compose.foundation:foundation:1.7.8")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
