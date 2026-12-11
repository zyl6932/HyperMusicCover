pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        // miuix publishes to Maven Central, not Google. Asking Google first only makes the
        // resolution fail there (it answers 404 above a TLS handshake this network drops).
        maven("https://repo1.maven.org/maven2") {
            content { includeGroup("top.yukonga.miuix.kmp") }
        }
        google()
        mavenCentral()
        // SuperLyricApi publishes through JitPack only - nothing else of ours lives there.
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.HChenX") }
        }
    }
}
rootProject.name = "HyperMusicCover"
include(":app")
