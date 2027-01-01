plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.detekt) apply false
}

/**
 * detekt-Konfiguration für alle Module: gemeinsame Regeldatei, Bericht als XML (damit die CI die
 * Befunde als Annotation anzeigen kann), keine Ausnahmen.
 */
subprojects {
    plugins.withId("io.gitlab.arturbosch.detekt") {
        extensions.configure<io.gitlab.arturbosch.detekt.extensions.DetektExtension>("detekt") {
            // `true`: Die Regeln behalten ihre Standard-Aktivierung (viele ältere detekt-Regeln sind
            // nur in der Standarddatei aktiv, nicht im Code annotiert). Abgeschaltet wird gezielt
            // über die Regelsätze in `config/detekt/detekt.yml`.
            buildUponDefaultConfig = true
            config.setFrom(rootProject.file("config/detekt/detekt.yml"))
            source.setFrom(files("src/main/kotlin"))
            parallel = true
            basePath = rootProject.projectDir.absolutePath
        }
        tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
            jvmTarget = "17"
            reports {
                xml.required.set(true)
                html.required.set(false)
                txt.required.set(false)
                sarif.required.set(false)
                md.required.set(false)
            }
        }
    }
}
