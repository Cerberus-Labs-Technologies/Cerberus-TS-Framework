plugins { kotlin("jvm") }
repositories {
    mavenCentral()
    exclusiveContent {
        forRepository { maven { url = uri("https://jitpack.io") } }
        filter { includeModule("com.github.Manevolent", "ts3j") }
    }
}
kotlin { jvmToolchain(21) }
dependencies {
    compileOnly(project(":"))
    testImplementation(project(":"))
    testImplementation(kotlin("test-junit5"))
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}
tasks.test {
    useJUnitPlatform()
    // Otherwise a @Test method that returns a value is skipped without failing the build.
    systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
    dependsOn(tasks.jar)
    systemProperty("cerberus.setup.jar", tasks.jar.get().archiveFile.get().asFile.absolutePath)
}
