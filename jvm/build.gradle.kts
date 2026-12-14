plugins {
    kotlin("jvm") version "2.3.20"
    application
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

sourceSets {
    main {
        kotlin.srcDir("../tool/src/main/kotlin/com/ajmarroquin/actuallight/core")
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    testImplementation(kotlin("test"))
}

application {
    mainClass.set("com.ajmarroquin.actuallight.jvm.CheckBalancesKt")
    applicationName = "check-balances"
}

tasks.test {
    useJUnitPlatform()
    // The sync tests run against a local Actual server; see README.
    environment("ACTUAL_TEST_SERVER", System.getenv("ACTUAL_TEST_SERVER") ?: "")
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// One self-contained jar: java -jar check-balances.jar
tasks.register<Jar>("fatJar") {
    archiveFileName.set("check-balances.jar")
    manifest { attributes["Main-Class"] = application.mainClass.get() }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith("jar") }.map { zipTree(it) } })
}
