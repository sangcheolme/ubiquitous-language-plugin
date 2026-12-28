import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.sangcheolme"
version = "0.21.1"

// 이 경로에 IDE가 없는 컴퓨터와 CI에서는 ideVersion을 내려받는다
val localIde = providers.gradleProperty("localIdePath").filter { file(it).exists() }
val ideVersion = providers.gradleProperty("ideVersion")

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        if (localIde.isPresent) local(localIde) else intellijIdea(ideVersion)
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
    pluginVerification {
        failureLevel = FailureLevel.ALL
        ides { if (localIde.isPresent) local(localIde) else create(IntelliJPlatformType.IntellijIdea, ideVersion) }
    }
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = provider { null }
        }
    }
    // 배포할 때만 환경 변수로 넘긴다. 인증서와 키는 저장소에 두지 않는다
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    publishing { token = providers.environmentVariable("PUBLISH_TOKEN") }
}

// 설정 검색에 넣을 문구를 영어로 만든다. 빌드하는 컴퓨터의 언어를 따르지 않게 한다
tasks.buildSearchableOptions { systemProperty("user.language", "en") }
tasks.withType<JavaCompile> { options.encoding = "UTF-8" }
// 구글 앱의 clientId와 clientSecret을 적은 파일. 저장소에 올리지 않는다.
// 구글 시트를 아직 공개하지 않으므로 -PgoogleApp을 넘긴 빌드에만 넣는다
if (providers.gradleProperty("googleApp").isPresent) {
    val googleOauth = layout.projectDirectory.file("google-oauth.properties").asFile
    require(googleOauth.exists()) { "google-oauth.properties가 없다" }
    tasks.processResources { from(googleOauth) { into("oauth") } }
}
tasks.test {
    // 테스트의 기대값은 한국어 화면을 기준으로 적었다
    jvmArgs("-Duser.language=ko")
    // 실제 Claude 계정을 호출하는 테스트는 LIVE_AI=1 일 때만 실행된다
    environment("LIVE_AI", providers.environmentVariable("LIVE_AI").getOrElse(""))
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}
