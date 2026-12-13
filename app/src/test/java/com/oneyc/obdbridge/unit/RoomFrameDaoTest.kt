package com.oneyc.obdbridge.unit

import androidx.room.Room
import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.upload.RoomFrameDao
import com.oneyc.obdbridge.upload.db.ObdBridgeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RoomFrameDaoTest {

    private lateinit var db: ObdBridgeDatabase
    private lateinit var dao: RoomFrameDao
    private val clock = FakeClock(1_000_000L)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            ObdBridgeDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = RoomFrameDao(db.pendingFrameDao(), clock)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun frame(
        id: UUID = UUID.randomUUID(),
        timestampUtcMs: Long = 1_000L,
        withGps: Boolean = true
    ) = TelemetryFrame(
        frameId = id,
        sessionId = UUID.fromString("00000000-0000-0000-0000-000000000001"),
        timestampUtcMs = timestampUtcMs,
        rpm = 980.0,
        speedKph = 42.5,
        coolantTempC = 90.0,
        throttlePosPct = 12.5,
        latitude = if (withGps) 51.5 else null,
        longitude = if (withGps) -0.123 else null,
        gpsAccuracyM = if (withGps) 5f else null,
        gpsTimestampUtcMs = if (withGps) timestampUtcMs else null,
        valuesJson = mapOf("RPM" to "410C 0d74", "SPEED" to "410D 2a")
    )

    @Test
    fun `insert and read back round trips every field`() = runBlocking {
        val original = frame()

        dao.insertFrame(original)

        val pending = dao.getPendingFrames(10)
        assertEquals(1, pending.size)
        assertEquals(original, pending.single())
        assertEquals(1, dao.countPending())
    }

    @Test
    fun `frame without gps round trips nulls`() = runBlocking {
        val original = frame(withGps = false)

        dao.insertFrame(original)

        assertEquals(original, dao.getPendingFrames(1).single())
    }

    @Test
    fun `duplicate frame id is ignored`() = runBlocking {
        val id = UUID.randomUUID()

        val first = dao.insertFrame(frame(id))
        val second = dao.insertFrame(frame(id))

        assertTrue(first >= 0)
        assertEquals(-1L, second)
        assertEquals(1, dao.countPending())
    }

    @Test
    fun `pending frames are ordered by timestamp`() = runBlocking {
        dao.insertFrame(frame(timestampUtcMs = 3_000))
        dao.insertFrame(frame(timestampUtcMs = 1_000))
        dao.insertFrame(frame(timestampUtcMs = 2_000))

        assertEquals(
            listOf(1_000L, 2_000L, 3_000L),
            dao.getPendingFrames(10).map { it.timestampUtcMs }
        )
    }

    @Test
    fun `markUploaded removes frames from the pending set`() = runBlocking {
        val original = frame()
        dao.insertFrame(original)

        assertEquals(1, dao.markUploaded(listOf(original.frameId)))

        assertEquals(0, dao.countPending())
        assertEquals(1, db.pendingFrameDao().countAll()) // retained until retention cleanup
    }

    @Test
    fun `deleteUploadedOlderThan keeps recent and pending rows`() = runBlocking {
        val old = frame(timestampUtcMs = 1_000)
        val recent = frame(timestampUtcMs = 2_000)
        val stillPending = frame(timestampUtcMs = 3_000)
        dao.insertFrame(old)
        dao.insertFrame(recent)
        dao.insertFrame(stillPending)

        dao.markUploaded(listOf(old.frameId)) // uploaded "now"
        clock.advance(2 * DAY_MS)
        dao.markUploaded(listOf(recent.frameId)) // uploaded 2 days later
        clock.advance(DAY_MS)

        val deleted = dao.deleteUploadedOlderThan(2)

        assertEquals(1, deleted)
        assertEquals(2, db.pendingFrameDao().countAll())
        assertEquals(1, dao.countPending())
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
