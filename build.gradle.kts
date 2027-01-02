import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.sangcheolme"
version = "0.25.0"

// Computers without an IDE at this path, and CI, download ideVersion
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
    // Passed as environment variables only when releasing. Certificates and keys stay out of the repository
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    publishing { token = providers.environmentVariable("PUBLISH_TOKEN") }
}

tasks.verifyPluginSignature { mustRunAfter(tasks.signPlugin) }
// Index the settings search in English, whatever the language of the building computer is
tasks.buildSearchableOptions { systemProperty("user.language", "en") }
tasks.withType<JavaCompile> { options.encoding = "UTF-8" }
// The file with the clientId and clientSecret of the Google app. Never commit it.
// It is bundled only in builds with -PgoogleApp, which scripts/sign.sh uses. Other builds do not offer Google Sheets
if (providers.gradleProperty("googleApp").isPresent) {
    val googleOauth = layout.projectDirectory.file("google-oauth.properties").asFile
    require(googleOauth.exists()) { "google-oauth.properties is missing" }
    tasks.processResources { from(googleOauth) { into("oauth") } }
}
tasks.test {
    // The tests expect the Korean UI
    jvmArgs("-Duser.language=ko")
    // Tests that call a real Claude account run only with LIVE_AI=1
    environment("LIVE_AI", providers.environmentVariable("LIVE_AI").getOrElse(""))
    testLogging {
        events("passed", "failed", "skipped")
        // Shows the message of a failure, such as the time a slow test took
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
