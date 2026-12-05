plugins {
    java
    id("xyz.jpenilla.run-paper") version "3.1.0"
}

group = "de.serverstats"
version = "1.0.3"

val paperApiVersion = "26.3.build.273-stable"
val hikariVersion = "7.1.0"
val sqliteVersion = "3.54.1.0"
val mariadbVersion = "3.5.11"
val mysqlVersion = "26.10.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    // Zur Laufzeit lädt Paper die Bibliotheken über "libraries:" in der plugin.yml.
    compileOnly("com.zaxxer:HikariCP:$hikariVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("com.zaxxer:HikariCP:$hikariVersion")
    testImplementation("org.xerial:sqlite-jdbc:$sqliteVersion")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
    options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:removal", "-Werror"))
}

tasks.processResources {
    filteringCharset = "UTF-8"
    val props = mapOf(
        "version" to project.version.toString(),
        "hikariVersion" to hikariVersion,
        "sqliteVersion" to sqliteVersion,
        "mariadbVersion" to mariadbVersion,
        "mysqlVersion" to mysqlVersion,
    )
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}

// Reproduzierbare Jar: lokal und in GitHub Actions bytegleich.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.test {
    useJUnitPlatform()
    // sqlite-jdbc lädt eine native Bibliothek (Java 25: sonst Warnung "restricted method").
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.runServer {
    minecraftVersion("26.3")
}
