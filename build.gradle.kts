import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.gradle.external.javadoc.StandardJavadocDocletOptions

plugins {
    id("java")
    id("xyz.jpenilla.run-paper") version "3.1.0"
    `maven-publish`
}

group = "io.github.team-sneakymouse"

version = providers.exec {
    workingDir(rootDir)
    commandLine("git", "show", "-s", "--format=%ct:%h", "--abbrev=12", "HEAD")
}.standardOutput.asText.map { commit ->
    val (timestamp, hash) = commit.trim().split(":", limit = 2)
    val date = DateTimeFormatter.ofPattern("yyyy.MM.dd").withZone(ZoneOffset.UTC)
        .format(Instant.ofEpochSecond(timestamp.toLong()))
    "$date-$hash"
}.get()

val paperVersion = "26.2.build.+"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://maven.playpro.com")
    maven("https://maven.sneakyrp.com/sneakymouse")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperVersion")
    compileOnly("net.coreprotect:coreprotect:22.4")
    compileOnly("io.github.team-sneakymouse:sneakyutils:2026.11.21-79fd06ca75c3")
    // Required plugin: the vault wall charges its prices through the economy (its jar carries these classes at runtime)
    compileOnly("io.github.team-sneakymouse:sneakyeconomy-api:2026.12.10-d669acb9b16a")
    // Optional (softdepend): vault-wall ownership, requirement and discount variables, only reached through wall/SneakyVariablesAccess
    compileOnly("io.github.team-sneakymouse:sneakyvariables:2026.11.21-e5dc5f044df7")
    // optional at runtime: SneakyDiagnostics measures the plugin when installed (integration/Probe.java); never bundled
    compileOnly("io.github.team-sneakymouse:SneakyDiagnostics-API:2026.10.30-3b422b67e32e")
    // Optional (softdepend): only reached through integration/
    // Optional (softdepend): magic-item lookups, only reached through integration/MagicItemHook
    compileOnly("io.github.team-sneakymouse:sneakyitems:2026.11.14-ab23dacd2d06") { isTransitive = false }
    compileOnly("io.github.team-sneakymouse:sneakycharactermanager-paper:2026.10.22-cb1ace342180") {
        exclude(group = "org.jetbrains.kotlin")
        isTransitive = false
    }

    testImplementation("io.papermc.paper:paper-api:$paperVersion")
    testImplementation("io.github.team-sneakymouse:sneakyutils:2026.11.21-79fd06ca75c3")
    // the vault purchase runs against an in-memory stand-in for the economy
    testImplementation("io.github.team-sneakymouse:sneakyeconomy-api:2026.12.10-d669acb9b16a")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    withSourcesJar()
    withJavadocJar()
}

base {
    archivesName.set("SneakyVaults")
}

tasks {
    processResources {
        inputs.property("version", project.version.toString())
        filesMatching("plugin.yml") {
            expand("version" to project.version.toString())
        }
    }

    compileJava {
        options.release.set(25)
    }

    jar {
        archiveFileName.set("SneakyVaults-${project.version}.jar")
    }

    test {
        useJUnitPlatform()
    }

    runServer {
        minecraftVersion("26.2")
    }

    withType<Javadoc>().configureEach {
        (options as StandardJavadocDocletOptions).apply {
            encoding = "UTF-8"
            addStringOption("Xdoclint:none", "-quiet")
        }
        isFailOnError = false
    }
}

publishing {
    publications {
        create<MavenPublication>("library") {
            artifactId = "sneakyvaults"
            from(components["java"])
            pom {
                name.set("SneakyVaults")
                description.set("Paper plugin for player vault storage with templates and admin tools.")
                url.set("https://github.com/Team-Sneakymouse/SneakyVaults")
                properties.put("sneakyrp.deployment.type", "paper-plugin")
                licenses {
                    license {
                        name.set("GNU General Public License v3.0")
                        url.set("https://www.gnu.org/licenses/gpl-3.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("team-sneakymouse")
                        name.set("Team Sneakymouse")
                        url.set("https://github.com/Team-Sneakymouse")
                    }
                }
                scm {
                    url.set("https://github.com/Team-Sneakymouse/SneakyVaults")
                    connection.set("scm:git:https://github.com/Team-Sneakymouse/SneakyVaults.git")
                }
            }
        }
    }
    repositories {
        maven {
            name = "sneakyrp"
            url = uri("https://maven.sneakyrp.com/sneakymouse")
            credentials(PasswordCredentials::class)
            authentication {
                create<org.gradle.authentication.http.BasicAuthentication>("basic")
            }
        }
    }
}

tasks.withType<PublishToMavenRepository>().configureEach {
    dependsOn(tasks.check)
}
