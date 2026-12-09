package com.oneyc.obdbridge.di

/**
 * FakeClock — Deterministic time for trip lifecycle tests.
 */
class FakeClock {
    var currentTimeMillis: Long = System.currentTimeMillis()

    fun advance(deltaMs: Long) {
        currentTimeMillis += deltaMs
    }

    fun now(): Long = currentTimeMillis
}
