package app.radiograb.capture

import kotlin.system.exitProcess

/**
 * Einstiegspunkt der Selbsttests.
 *
 * Aufruf (ohne Gradle/Maven, nur JDK + kotlinc):
 * ```
 * tools/run-selftest.sh
 * ```
 * Exit-Code 0 = alle Tests grün.
 */
fun main() {
    println("RadioGrab capture-core self test")
    println("=".repeat(72))

    Mp3Tests.register()
    IcyTests.register()
    StreamTitleTests.register()
    PlaylistTests.register()
    HttpTests.register()
    SupervisorTests.register()
    MixTests.register()
    ExportTests.register()
    TailSplitTests.register()
    app.radiograb.catalog.CatalogTests.register()
    app.radiograb.catalog.StationPlaylistImportTests.register()
    app.radiograb.catalog.StationQualityTests.register()
    app.radiograb.catalog.CatalogCacheTests.register()
    app.radiograb.metadata.MetadataTests.register()
    app.radiograb.recovery.RecoveryTests.register()
    app.radiograb.recovery.QuarantineTests.register()
    SilenceTests.register()
    SplitTests.register()
    WriterTests.register()
    AbortTests.register()
    app.radiograb.catalog.CatalogLookupTests.register()
    app.radiograb.metadata.RateLimitTests.register()

    val ok = T.summary()
    exitProcess(if (ok) 0 else 1)
}
