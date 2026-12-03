package com.safeloop.app

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.SecureRandom

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BleProximityTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("safeloop", Context.MODE_PRIVATE)

    @Test fun tokenRoundTripsThroughServiceData() {
        val bytes = BleToken.bytes("0a1bff00")!!
        assertArrayEquals(byteArrayOf(0x0a, 0x1b, 0xff.toByte(), 0x00), bytes)
        assertEquals("0a1bff00", BleToken.fromServiceData(bytes))
        assertEquals(8, BleToken.random(SecureRandom()).length)
    }

    @Test fun otherSignalsAreNotTokens() {
        assertNull(BleToken.fromServiceData(null))
        assertNull(BleToken.fromServiceData(byteArrayOf(1, 2, 3)))
        assertNull(BleToken.fromServiceData(ByteArray(5)))
        assertNull(BleToken.bytes("0A1BFF00"))
        assertNull(BleToken.bytes("0a1bff"))
        assertNull(BleToken.bytes("zz1bff00"))
    }

    @Test fun collectorKeepsStrongestLastAndCount() {
        val c = NearbyCollector()
        c.add("aaaaaaaa", -80, 1_000)
        c.add("aaaaaaaa", -62, 2_000)
        c.add("aaaaaaaa", -75, 3_000)
        val p = c.snapshot().single()
        assertEquals(-62, p.rssi)
        assertEquals(-75, p.last)
        assertEquals(3_000, p.seenAt)
        assertEquals(3, p.count)
    }

    @Test fun lateArrivingOlderReadingDoesNotBecomeLast() {
        val c = NearbyCollector()
        c.add("aaaaaaaa", -70, 5_000)
        c.add("aaaaaaaa", -90, 4_000)
        val p = c.snapshot().single()
        assertEquals(-70, p.last)
        assertEquals(5_000, p.seenAt)
    }

    @Test fun collectorOrdersByStrengthAndSkipsOwnAndBadReadings() {
        val c = NearbyCollector(ownToken = "00000000")
        c.add("00000000", -40, 1)
        c.add("bbbbbbbb", -70, 1)
        c.add("aaaaaaaa", -55, 1)
        c.add("cccccccc", -70, 1)
        c.add("dddddddd", 0, 1)
        c.add("eeeeeeee", -128, 1)
        c.add("not-hex!", -50, 1)
        assertEquals(listOf("aaaaaaaa", "bbbbbbbb", "cccccccc"), c.snapshot().map { it.token })
        c.clear()
        assertTrue(c.snapshot().isEmpty())
    }

    @Test fun nearbyRecordRoundTrips() {
        val record = NearbyRecord("alert-1", 1_700_000_000_000, listOf(NearbyPhone("aaaaaaaa", -55, -60, 1_700_000_005_000, 7)), "꺼짐, 다시\n시도")
        val back = NearbyRecord.decode(record.encode())!!
        assertEquals(record.alertId, back.alertId)
        assertEquals(record.detectedAt, back.detectedAt)
        assertEquals(record.phones, back.phones)
        assertEquals("꺼짐  다시 시도", back.note)
        assertNull(NearbyRecord.decode(null))
        assertNull(NearbyRecord.decode("broken"))
    }

    @Test fun shiftTokenStaysForOneAttendanceAndChangesForNext() {
        prefs.edit().clear().commit()
        val first = BleProximity.shiftToken(prefs, "att-1")
        assertEquals(first, BleProximity.shiftToken(prefs, "att-1"))
        assertNotEquals(first, BleProximity.shiftToken(prefs, "att-2"))
    }

    @Test fun measureCsvBlocksFormulasButKeepsNegativeNumbers() {
        assertEquals("\"-67\"", BleMeasureLog.csvCell("-67"))
        assertEquals("\"'=1+1\"", BleMeasureLog.csvCell("=1+1"))
        assertEquals("\"'-층\"", BleMeasureLog.csvCell("-층"))
        assertEquals("\"벽 \"\"두껍\"\" 1개\"", BleMeasureLog.csvCell("벽 \"두껍\" 1개"))
        val row = BleMeasureLog.row(0, "11111111", "22222222", -70, "같은 층, 10m")
        assertEquals("\"1970-01-01 09:00:00.000\",\"11111111\",\"22222222\",\"-70\",\"같은 층, 10m\"", row)
    }

    @Test fun serviceIsOffUnlessTurnedOn() {
        assertFalse(Features.BLE_PROXIMITY)
        val app = RuntimeEnvironment.getApplication()
        prefs.edit().clear().commit()
        assertFalse(BleProximity.inService(app))
    }
}
