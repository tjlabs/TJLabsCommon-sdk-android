// Common SDK 3.0. 툴체인은 Jupiter SDK 3.0(feat/sdk-3.0)과 같다.
// 네 모듈을 Gradle 복합 빌드로 묶어 빌드하므로(jupiter-sdk-3.0 docs/automation.md "묶어서 빌드") AGP · Kotlin 버전을 맞춘다.
plugins {
    id("com.android.library") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}

val jitpackAuthToken: String? = (
    findProperty("authToken") as String?
        ?: System.getenv("JITPACK_AUTH_TOKEN")
    )
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

allprojects {
    repositories {
        google()
        mavenCentral()
        maven(url = "https://jitpack.io") {
            if (!jitpackAuthToken.isNullOrBlank()) {
                credentials {
                    username = jitpackAuthToken
                    password = ""
                }
            }
        }
        mavenLocal()
    }
    group = "com.github.tjlabs"
}
