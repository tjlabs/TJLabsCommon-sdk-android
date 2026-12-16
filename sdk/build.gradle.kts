plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("maven-publish")
}

// SDK 버전은 3.MINOR.PATCH (jupiter-sdk-3.0 docs/versioning.md). 정식 배포는 3.1.0 부터.
val commonSdkVersion = "3.0.0"

val sdkGitHash: String = try {
    val proc = ProcessBuilder("git", "rev-parse", "--short=12", "HEAD")
        .directory(rootDir).redirectErrorStream(true).start()
    proc.waitFor()
    proc.inputStream.bufferedReader().readText().trim().ifEmpty { "unknown" }
} catch (_: Throwable) { "unknown" }

android {
    namespace = "com.tjlabs.tjlabscommon_sdk_android"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        buildConfigField("String", "TJLABS_COMMON_SDK_VERSION", "\"$commonSdkVersion\"")
        buildConfigField("String", "TJLABS_COMMON_SDK_GIT_HASH", "\"$sdkGitHash\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    // Jupiter SDK 3.0 과 같은 바이트코드 대상 (JVM 11).
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                groupId = "com.github.tjlabs"
                artifactId = "TJLabsCommon-sdk-android"
                version = commonSdkVersion
            }
        }
    }
}
