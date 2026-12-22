plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("maven-publish")
}

// SDK 버전은 3.MINOR.PATCH (jupiter-sdk-3.0 docs/versioning.md). 정식 배포는 3.1.0 부터.
val commonSdkVersion = "3.0.0"

val specCore = "unknown"
val specDesign = "unknown"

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
        // spec.lock 이 아직 없다 (jupiter-sdk-3.0 docs/versioning.md). 생기면 그 값을 읽어 넣는다.
        buildConfigField("String", "TJLABS_COMMON_SPEC_CORE", "\"$specCore\"")
        buildConfigField("String", "TJLABS_COMMON_SPEC_DESIGN", "\"$specDesign\"")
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
        // 모듈 안에서는 모듈 사이 전용 API 를 그대로 쓴다.
        freeCompilerArgs += listOf("-opt-in=com.tjlabs.tjlabscommon_sdk_android.CommonInternalApi")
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
    // platform.md "외부 의존": kotlinx-coroutines (버전은 Auth A-10 에서 정함 — 지금은 Kotlin 2.0.21 과 맞는 1.8.1)
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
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
