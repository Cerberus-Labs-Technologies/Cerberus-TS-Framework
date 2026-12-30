
plugins {
    kotlin("jvm") version "2.4.21"
    `java-library`
    `maven-publish`
    application
}

group = "labs.cerberus"
version = "2.0.0-SNAPSHOT"
description = "Cerberus TS — TeamSpeak plugin framework by Cerberus Labs"

repositories {
    mavenCentral()
    exclusiveContent {
        forRepository {
            maven {
                url = uri("https://jitpack.io")
            }
        }
        filter {
            includeModule("com.github.Manevolent", "ts3j")
        }
    }
}

kotlin {
    jvmToolchain(21)
}

java {
    withSourcesJar()
}

application {
    mainClass.set("labs.cerberus.ts.MainKt")
}

// ==========================================
// Webinterface
// ==========================================

val webDirectory = layout.projectDirectory.dir("web")

val webInstall = tasks.register<Exec>("webInstall") {
    group = "build"
    description = "Install the locked web interface dependencies"
    workingDir(webDirectory)

    commandLine(
        providers.environmentVariable("CERBERUS_NPM").getOrElse("npm"),
        "ci",
        "--no-fund",
        "--no-audit"
    )

    inputs.files(
        webDirectory.file("package.json"),
        webDirectory.file("package-lock.json")
    )
    outputs.dir(webDirectory.dir("node_modules"))
}

val webBuild = tasks.register<Exec>("webBuild") {
    group = "build"
    description = "Build the React/shadcn interface and its bundled asset manifest"

    dependsOn(webInstall)
    workingDir(webDirectory)

    commandLine(
        providers.environmentVariable("CERBERUS_NPM").getOrElse("npm"),
        "run",
        "build"
    )

    inputs.files(fileTree(webDirectory) {
        exclude(
            "node_modules/**",
            "dist/**",
            "shots/**",
            ".taste-skill/**",
            "*.tsbuildinfo"
        )
    })
    outputs.dir(webDirectory.dir("dist"))
}

tasks.processResources {
    dependsOn(webBuild)
    from(webDirectory.dir("dist")) {
        into("web")
    }
}

// ==========================================
// Video Worker
// ==========================================

val videoInstall = tasks.register<Exec>("videoInstall") {
    group = "build"
    description = "Install the locked TS6 video worker dependencies"

    workingDir(layout.projectDirectory.dir("video"))

    commandLine(
        providers.environmentVariable("CERBERUS_NPM").getOrElse("npm"),
        "ci",
        "--omit=dev",
        "--no-fund",
        "--no-audit"
    )

    inputs.files(
        "video/package.json",
        "video/package-lock.json"
    )
    outputs.dir("video/node_modules")
}

val videoTest = tasks.register<Exec>("videoTest") {
    group = "verification"

    dependsOn(videoInstall)
    workingDir(layout.projectDirectory.dir("video"))

    commandLine(
        providers.environmentVariable("CERBERUS_NPM").getOrElse("npm"),
        "test"
    )

    inputs.files(fileTree("video") {
        exclude("node_modules/**")
    })
    outputs.upToDateWhen { false }
}

tasks.named("check") {
    dependsOn(videoTest)
}

tasks.named("distTar") {
    dependsOn(videoInstall)
}

tasks.named("distZip") {
    dependsOn(videoInstall)
}

tasks.named<Sync>("installDist") {
    dependsOn(videoInstall)

    providers.gradleProperty("cerberus.install.dir").orNull?.let {
        destinationDir = file(it)
    }
}

// ==========================================
// Distribution
// ==========================================

distributions {
    main {
        contents {
            from(
                "README.md",
                "LICENSE",
                "NOTICE",
                "CHANGELOG.md",
                "SECURITY.md"
            )

            from("config") {
                include("cerberus.example.properties")
                into("config")
            }

            from("docs") {
                into("docs")
            }

            from("video") {
                exclude("test/**", "test-placeholder.tmp")
                into("video")
            }
        }
    }
}

// ==========================================
// Dependencies
// ==========================================

dependencies {
    implementation(
        "com.github.Manevolent:ts3j:db57d60c989e399626aa16d921390f5033e6cdeb"
    ) {
        exclude(
            group = "org.bouncycastle",
            module = "bcprov-jdk15on"
        )
    }

    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("io.github.jaredmdobson:concentus:1.0.2")
    implementation("com.github.mwiede:jsch:2.28.10")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.23.1")
    implementation("org.eclipse.angus:angus-mail:2.0.5")
    implementation("org.yaml:snakeyaml:2.7")

    api("jakarta.persistence:jakarta.persistence-api:3.2.0")

    implementation("org.hibernate.orm:hibernate-core:7.4.18.Final")
    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("io.github.classgraph:classgraph:6.0.3")

    runtimeOnly("org.mariadb.jdbc:mariadb-java-client:4.0.0")

    testImplementation(kotlin("test-junit5"))
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testImplementation("org.apache.sshd:sshd-core:2.21.0")
    testImplementation("com.h2database:h2:2.6.260")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}

// ==========================================
// Tests
// ==========================================

tasks.test {
    useJUnitPlatform()
    // Otherwise a @Test method that returns a value is skipped without failing the build.
    systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
    // Only classes marked with @Execution(CONCURRENT) make use of it; everything else stays in order.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")

    dependsOn(
        ":examples:welcome-plugin:jar",
        ":examples:music-plugin:jar",
        ":examples:pelican-plugin:jar"
    )

    inputs.files(
        project(":examples:welcome-plugin").tasks.named("jar"),
        project(":examples:music-plugin").tasks.named("jar"),
        project(":examples:pelican-plugin").tasks.named("jar")
    )

    systemProperty(
        "cerberus.example.jar",
        layout.projectDirectory.file(
            "examples/welcome-plugin/build/libs/welcome-plugin.jar"
        ).asFile.absolutePath
    )

    systemProperty(
        "cerberus.music.jar",
        layout.projectDirectory.file(
            "examples/music-plugin/build/libs/music-plugin.jar"
        ).asFile.absolutePath
    )

    systemProperty(
        "cerberus.pelican.jar",
        layout.projectDirectory.file(
            "examples/pelican-plugin/build/libs/pelican-plugin.jar"
        ).asFile.absolutePath
    )
}

// ==========================================
// JAR Metadata
// ==========================================

tasks.jar {
    manifest {
        attributes(
            "Implementation-Title" to "Cerberus TS",
            "Implementation-Version" to project.version,
            "Implementation-Vendor" to "Cerberus Labs"
        )
    }
}

// ==========================================
// Sonatype Nexus Maven Publishing
// ==========================================

publishing {
    publications {
        create<MavenPublication>("library") {
            from(components["java"])

            pom {
                name.set("Cerberus TS")
                description.set(
                    "TeamSpeak plugin framework in Kotlin by Cerberus Labs"
                )

                developers {
                    developer {
                        name.set("Cerberus Labs")
                    }
                }

                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/license/mit/")
                    }
                }
            }
        }
    }

    // Nexus Repository automatisch anhand der Version wählen
    repositories {
        maven {
            name = "nexus"

            val repositoryName = if (
                project.version.toString().endsWith("-SNAPSHOT")
            ) {
                "maven-snapshots"
            } else {
                "maven-releases"
            }

            url = uri(
                "https://nexus.cerberus-labs.tech/repository/$repositoryName/"
            )

            // Zugangsdaten kommen aus Jenkins Credentials
            credentials {
                username = providers.environmentVariable(
                    "NEXUS_USERNAME"
                ).orNull

                password = providers.environmentVariable(
                    "NEXUS_PASSWORD"
                ).orNull
            }
        }
    }
}
