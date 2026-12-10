package com.oneyc.obdbridge.core

/**
 * Time abstraction — injectable so trip/telemetry logic can be tested deterministically.
 */
interface Clock {
    fun nowUtcMs(): Long
}

/** Production clock backed by the system wall clock. */
object SystemClock : Clock {
    override fun nowUtcMs(): Long = System.currentTimeMillis()
}

/**
 * Deterministic clock for tests. Advancing time is explicit.
 *
 * Kept in `main` so unit tests can share it without duplicating the type; it is never
 * referenced by production code paths (only the real [SystemClock] is used at runtime).
 */
class FakeClock(initialUtcMs: Long = 0L) : Clock {
    var currentTimeMillis: Long = initialUtcMs

    override fun nowUtcMs(): Long = currentTimeMillis

    fun advance(deltaMs: Long) {
        currentTimeMillis += deltaMs
    }
}
