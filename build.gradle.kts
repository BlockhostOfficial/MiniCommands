plugins {
    base
    java
    id("xyz.jpenilla.run-velocity") version "3.2.0"
    id("com.diffplug.spotless") version "8.12.0"
    id("net.ltgt.errorprone") version "5.2.0"
    id("com.github.spotbugs") version "6.5.15"
    id("org.openrewrite.rewrite") version "7.39.0"
}

tasks.named<UpdateDaemonJvm>("updateDaemonJvm") {
    languageVersion = JavaLanguageVersion.of(25)
}

spotless {
    java {
        trimTrailingWhitespace()
        leadingTabsToSpaces(2)
        endWithNewline()
    }
}

rewrite {
    activeRecipe("org.openrewrite.staticanalysis.CommonStaticAnalysis")
    activeRecipe("org.openrewrite.staticanalysis.CodeCleanup")
    activeRecipe("org.openrewrite.staticanalysis.JavaApiBestPractices")
    activeRecipe("org.openrewrite.java.migrate.UpgradeToJava25")
    isExportDatatables = true
}

spotbugs {
    excludeFilter = file("config/spotbugs-exclude.xml")
}

group = "net.blockhost"
version = "1.0.2"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") {
        name = "papermc"
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

val velocityApiVersion = "4.4.2"

dependencies {
    errorprone("com.google.errorprone:error_prone_core:2.54.0")
    spotbugs("com.github.spotbugs:spotbugs:4.10.5")

    rewrite("org.openrewrite.recipe:rewrite-static-analysis:2.41.1")
    rewrite("org.openrewrite.recipe:rewrite-migrate-java:3.42.1")
    rewrite("org.openrewrite.recipe:rewrite-rewrite:0.30.0")

    val velocityApi = "com.velocitypowered:velocity-api:$velocityApiVersion"
    compileOnly(velocityApi)
    annotationProcessor(velocityApi)
    testImplementation(velocityApi)

    compileOnly("net.kyori:adventure-text-minimessage:5.2.0")
    compileOnly("io.github.miniplaceholders:miniplaceholders-api:3.2.0")

    compileOnly("org.projectlombok:lombok:1.18.48")
    annotationProcessor("org.projectlombok:lombok:1.18.48")
}

val reloadTest = tasks.register<JavaExec>("reloadTest") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "net.blockhost.minicommands.MiniCommandReloadTest"
    systemProperty("java.io.tmpdir", temporaryDir.absolutePath)
    // The clean task can remove this directory after Gradle configures the JVM.
    doFirst {
        temporaryDir.mkdirs()
    }
}

tasks.test {
    // The dependency-free test runner executes this class.
    exclude("**/MiniCommandReloadTest*.class")
    dependsOn(reloadTest)
}

tasks.runVelocity {
    velocityVersion(velocityApiVersion)
}
