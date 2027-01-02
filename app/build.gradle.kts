plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.detekt)
    jacoco
}

android {
    namespace = "app.radiograb.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.radiograb"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // Instrumented-Tests liegen unter `src/androidTest` und laufen nur auf einem Gerät/Emulator.
        // In der CI werden sie **kompiliert** (`assembleDebugAndroidTest`), nicht ausgeführt.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    /**
     * Signatur für Release-Builds — **nur aus der Umgebung**, nie aus dem Repo.
     *
     * Warum so: Ein Keystore samt Passwort im Git wäre der klassische Weg, eine App zu verbrennen
     * (wer ihn hat, kann „Updates“ veröffentlichen). Deshalb liest der Build die Werte aus
     * `RADIOGRAB_KEYSTORE`, `RADIOGRAB_KEYSTORE_PASSWORD`, `RADIOGRAB_KEY_ALIAS` und
     * `RADIOGRAB_KEY_PASSWORD`. Fehlen sie, entsteht ein unsigniertes Release-APK — F-Droid baut
     * ohnehin selbst.
     */
    signingConfigs {
        create("release") {
            val storePath = System.getenv("RADIOGRAB_KEYSTORE")
            if (!storePath.isNullOrBlank()) {
                storeFile = file(storePath)
                storePassword = System.getenv("RADIOGRAB_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RADIOGRAB_KEY_ALIAS")
                keyPassword = System.getenv("RADIOGRAB_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 bewusst noch aus: Ohne Gerätetest wäre ein abgespeckter Build blind geraten
            // (Room, Media3 und die Compose-Reflexion brauchen Regeln, die man prüfen muss).
            isMinifyEnabled = false
            isShrinkResources = false
            if (!System.getenv("RADIOGRAB_KEYSTORE").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    /**
     * Robolectric (Ebene L1, `docs/12`): Room, DAOs und Ressourcen im JVM-Test.
     *
     * Ohne `isIncludeAndroidResources` findet Robolectric die `assets`/`res` der App nicht und
     * `ApplicationProvider` liefert eine halbe Umgebung. Die SDK-Stufe steht in
     * `src/test/resources/robolectric.properties`.
     */
    /**
     * Lint: `app/lint.xml` schaltet nur Versionshinweise ab (siehe Datei selbst). Alles andere bleibt
     * Fehler bzw. Warnung und blockiert den Lauf bei einem Fehler.
     */
    lint {
        lintConfig = file("lint.xml")
        warningsAsErrors = false
        abortOnError = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

/**
 * Robolectric lädt beim ersten Lauf die Android-Jar und braucht dafür mehr Platz als die 512 MB, die
 * Gradle einer Test-JVM standardmäßig gibt — ein Lauf in der CI brach deshalb ohne Testfehler ab.
 */
tasks.withType<Test>().configureEach {
    maxHeapSize = "1536m"
    // Abdeckung messen (JaCoCo). `isIncludeNoLocationClasses` ist für Robolectric Pflicht: Es lädt
    // Android-Klassen aus einem In-Memory-Loader, ohne das Flag fehlen sie im Bericht.
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

/**
 * Abdeckungsbericht der JVM-Tests (Ebene L1, `docs/12`).
 *
 * Warum überhaupt: Bis hierher wurden Testlücken nach Augenschein gefüllt. Eine Zahl je Paket sagt,
 * wo wirklich niemand hinsieht — und sie ist billig zu haben, weil die Tests ohnehin laufen.
 * Gemessen werden nur eigene Klassen (kein `R`, kein `BuildConfig`, keine generierten Room- und
 * Compose-Reste) und nur die Quellen unter `src/main/kotlin`.
 */
tasks.register<org.gradle.testing.jacoco.tasks.JacocoReport>("coverageReport") {
    group = "verification"
    description = "Zeilenabdeckung der JVM-Tests je Paket (XML + CSV)."
    dependsOn("testDebugUnitTest")
    reports {
        xml.required.set(true)
        csv.required.set(true)
        html.required.set(false)
    }
    classDirectories.setFrom(
        files(
            fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) {
                exclude(
                    "**/R.class",
                    "**/R\$*.class",
                    "**/BuildConfig.*",
                    "**/*_Factory.class",
                    "**/*_Impl.class",
                    "**/*_MembersInjector.class",
                    "**/*\$*\$*Inject*.class",
                )
            },
        ),
    )
    sourceDirectories.setFrom(files("src/main/kotlin"))
    executionData.setFrom(fileTree(layout.buildDirectory) { include("jacoco/testDebugUnitTest.exec") })
}

dependencies {
    implementation(project(":core-capture"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.media3.exoplayer)
    // HLS-Wiedergabe (.m3u8): Der Katalog liefert solche Sender, ohne dieses Modul kann ExoPlayer
    // sie nicht abspielen. Aufnehmen bleibt bewusst unmöglich (Segmentliste, docs/03).
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)

    // Room: Metadaten-Cache, Export-Status und Verlauf der Aufnahmen (docs/02, M4/M5).
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    // L1: Android-Klassen (Context, SQLite, Ressourcen) im JVM-Test — siehe `docs/12`.
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)

    // Gerätetests (docs/11): Compose-UI-Smoke-Tests und ein echter LAN-Server-Lauf.
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
