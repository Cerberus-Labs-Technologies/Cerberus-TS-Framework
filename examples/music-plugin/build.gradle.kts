plugins { kotlin("jvm") }
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
dependencies {
    compileOnly(project(":"))
    compileOnly("com.fasterxml.jackson.module:jackson-module-kotlin:2.23.0")
}
