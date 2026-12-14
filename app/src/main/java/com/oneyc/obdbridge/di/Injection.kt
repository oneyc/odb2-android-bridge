package com.oneyc.obdbridge.di

import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.settings.AppSettings
import com.oneyc.obdbridge.upload.FrameDao
import com.oneyc.obdbridge.upload.TelemetryUploader

/**
 * Dependency injection — simple manual DI for now.
 *
 * OBD/uploader are factories rather than instances so a new recording Start always uses
 * the current settings (MAC, mode, credentials) without restarting the whole app.
 *
 * The container is replaceable so secure-storage recovery can re-run the composition root
 * without killing the process.
 */
object Injection {

    data class Container(
        val settings: AppSettings,
        val frameDao: FrameDao,
        val obdSourceFactory: () -> ObdDataSource,
        val uploaderFactory: () -> TelemetryUploader
    )

    @Volatile
    private var container: Container? = null

    val isInitialized: Boolean
        get() = container != null

    val settings: AppSettings
        get() = requireNotNull(container) { "Injection is not initialized" }.settings

    val frameDao: FrameDao
        get() = requireNotNull(container) { "Injection is not initialized" }.frameDao

    val obdSourceFactory: () -> ObdDataSource
        get() = requireNotNull(container) { "Injection is not initialized" }.obdSourceFactory

    val uploaderFactory: () -> TelemetryUploader
        get() = requireNotNull(container) { "Injection is not initialized" }.uploaderFactory

    fun init(
        settings: AppSettings,
        frameDao: FrameDao,
        obdSourceFactory: () -> ObdDataSource,
        uploaderFactory: () -> TelemetryUploader
    ) {
        install(Container(settings, frameDao, obdSourceFactory, uploaderFactory))
    }

    /** Atomically replace the whole graph (used by bootstrap/reset). */
    fun install(newContainer: Container) {
        container = newContainer
    }

    fun reset() {
        container = null
    }
}
