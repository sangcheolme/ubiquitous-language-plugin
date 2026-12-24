import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.ubiquitous"
version = "0.2.0"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        local(providers.gradleProperty("localIdePath"))
        pluginVerifier()
        testBundledPlugin("com.intellij.java")
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Plugin.Java)
    }
    testImplementation("junit:junit:4.13.2")
}

intellijPlatform {
    buildSearchableOptions = false
    pluginVerification {
        ides { local(providers.gradleProperty("localIdePath")) }
    }
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = provider { null }
        }
    }
}

tasks.withType<JavaCompile> { options.encoding = "UTF-8" }
tasks.test {
    // 실제 Claude 계정을 호출하는 테스트는 LIVE_AI=1 일 때만 실행된다
    environment("LIVE_AI", providers.environmentVariable("LIVE_AI").getOrElse(""))
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}
