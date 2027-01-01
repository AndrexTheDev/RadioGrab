plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.detekt)
}

kotlin {
    jvmToolchain(17)
    sourceSets {
        // Der Kern bleibt ohne Android-Abhängigkeit; die Quellen liegen weiterhin dort, wo der
        // Gradle-freie Selbsttest (`tools/run-selftest.sh`) sie findet.
        named("main") { kotlin.srcDir("src/main/kotlin") }
        named("test") { kotlin.srcDir("src/test/kotlin") }
    }
}

/**
 * Die Tests des Kerns benutzen ein eigenes, abhängigkeitsfreies Harness (`object T`) mit
 * `main()` statt JUnit — damit sie auch ohne Gradle laufen. Dieser Task führt sie aus, und
 * `check` hängt daran, sodass CI und lokaler Lauf dasselbe prüfen.
 */
val coreSelfTest by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Führt die abhängigkeitsfreien Selbsttests des Aufnahme-Kerns aus."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("app.radiograb.capture.TestMainKt")
}

tasks.named("check") { dependsOn(coreSelfTest) }
