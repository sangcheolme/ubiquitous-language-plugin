import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.ubiquitous"
version = "0.18.0"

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
        bundledPlugin("com.intellij.mcpServer")
        bundledPlugin("com.intellij.platform.vcs")
        bundledModule("intellij.platform.vcs.core")
        bundledModule("intellij.platform.vcs.dvcs")
        bundledModule("intellij.platform.vcs.dvcs.impl")
        bundledModule("intellij.platform.vcs.shared")
        bundledModule("intellij.platform.vcs.impl.shared")
        bundledModule("intellij.platform.vcs.log")
        bundledModule("intellij.platform.vcs.log.impl")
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
        // Rename 목록의 표시(RenameMarks)가 내부 API를 쓴다. 보고서에는 남기고 실패로 처리하지 않는다. 마켓 공개 전에 다시 정한다
        failureLevel = FailureLevel.ALL - FailureLevel.INTERNAL_API_USAGES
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
// 구글 앱의 clientId와 clientSecret을 적은 파일. 저장소에 올리지 않으며, 없으면 사용자가 앱을 직접 등록해야 한다
val googleOauth = layout.projectDirectory.file("google-oauth.properties").asFile
tasks.processResources { from(googleOauth) { into("oauth") } }
tasks.buildPlugin {
    val file = googleOauth
    doLast { if (!file.exists()) logger.warn("google-oauth.properties가 없어 구글 앱을 넣지 않았다. 배포용 빌드라면 먼저 만든다") }
}
tasks.test {
    // 테스트의 기대값은 한국어 화면을 기준으로 적었다
    jvmArgs("-Duser.language=ko")
    // 실제 Claude 계정을 호출하는 테스트는 LIVE_AI=1 일 때만 실행된다
    environment("LIVE_AI", providers.environmentVariable("LIVE_AI").getOrElse(""))
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}
