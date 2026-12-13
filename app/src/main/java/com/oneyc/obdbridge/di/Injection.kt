package com.oneyc.obdbridge.di

import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.settings.AppSettings
import com.oneyc.obdbridge.upload.FrameDao
import com.oneyc.obdbridge.upload.TelemetryUploader

/**
 * Dependency injection — simple manual DI for now.
 * Replace with Hilt/Koin later if the graph grows.
 */
object Injection {
    lateinit var settings: AppSettings
        private set

    lateinit var obdDataSource: ObdDataSource
        private set

    lateinit var uploader: TelemetryUploader
        private set

    lateinit var frameDao: FrameDao
        private set

    /** False when [init] failed (e.g. keystore error); callers can fall back to defaults. */
    val isInitialized: Boolean
        get() = ::obdDataSource.isInitialized

    fun init(
        settings: AppSettings,
        obdDataSource: ObdDataSource,
        uploader: TelemetryUploader,
        frameDao: FrameDao
    ) {
        this.settings = settings
        this.obdDataSource = obdDataSource
        this.uploader = uploader
        this.frameDao = frameDao
    }
}
