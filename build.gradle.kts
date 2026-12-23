import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType

buildscript {
    repositories { mavenCentral() }
    dependencies {
        classpath("org.commonmark:commonmark:0.23.0")
        classpath("org.commonmark:commonmark-ext-gfm-tables:0.23.0")
    }
}

plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
    id("io.gitlab.arturbosch.detekt") version "1.23.8"
}

group = "io.github.mgalbis"
version = "0.1.0"

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        intellijIdeaCommunity("2024.3.5")
        bundledPlugin("org.intellij.plugins.markdown")
    }
    implementation("org.commonmark:commonmark:0.23.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.23.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.23.0")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

kotlin { jvmToolchain(21) }

detekt {
    buildUponDefaultConfig = true
    config.setFrom(files("config/detekt/detekt.yml"))
    baseline = file("config/detekt/baseline.xml")
}

// The plugin description is the README section between the "Plugin description" markers.
val pluginDescription = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map { md ->
    val section = md.substringAfter("<!-- Plugin description -->", "")
        .substringBefore("<!-- Plugin description end -->").trim()
    require(section.isNotEmpty()) { "README.md is missing the <!-- Plugin description --> markers" }
    val ext = listOf(TablesExtension.create())
    val html = HtmlRenderer.builder().extensions(ext).build()
        .render(Parser.builder().extensions(ext).build().parse(section))
    val base = providers.gradleProperty("pluginRepositoryUrl").orElse("").get().trim()
    // Relative image paths only resolve on GitHub: make them absolute, or drop them if no base URL is set.
    Regex("""<img src="(?!https?://)([^"]+)"[^>]*>""").replace(html) { m ->
        if (base.isEmpty()) "" else """<img src="$base${m.groupValues[1]}" alt="MdTranslator" width="680">"""
    }.replace("<p></p>\n", "")
}

intellijPlatform {
    pluginConfiguration {
        description = pluginDescription
        ideaVersion {
            sinceBuild = "243"
            untilBuild = provider { null }
        }
    }
    pluginVerification {
        ides {
            ide(IntelliJPlatformType.IntellijIdeaCommunity, "2024.3.5")
            ide(IntelliJPlatformType.IntellijIdeaCommunity, "2025.2.4")
        }
    }
}
