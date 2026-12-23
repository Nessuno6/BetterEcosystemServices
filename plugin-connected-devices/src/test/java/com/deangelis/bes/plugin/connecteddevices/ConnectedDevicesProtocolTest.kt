package com.deangelis.bes.plugin.connecteddevices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectedDevicesProtocolTest {

    @Test
    fun roundTripEncodesAndDecodesSelfAndPeripherals() {
        val self = ConnectedDevicesProtocol.Entry(
            kind = ConnectedDevicesProtocol.Kind.Phone,
            name = "Galaxy S25 Ultra",
            percent = 78,
            charging = true,
            speed = 2,
        )
        val buds = ConnectedDevicesProtocol.Entry(
            kind = ConnectedDevicesProtocol.Kind.Earbuds,
            name = "Francesco's Buds4 Pro",
            percent = 72,
            ears = 72 to 75,
            chargingEars = false to true,
            casePercent = 84,
            caseCharging = false,
        )
        val watch = ConnectedDevicesProtocol.Entry(
            kind = ConnectedDevicesProtocol.Kind.Watch,
            name = "Galaxy Watch7",
            percent = 91,
        )

        val msg = ConnectedDevicesProtocol.encodeMessage(self, listOf(buds, watch))
        assertEquals("devices", msg.getString("t"))
        assertEquals(ConnectedDevicesProtocol.PROTOCOL_VERSION, msg.getInt("v"))

        val decoded = ConnectedDevicesProtocol.decodeMessage("peer-1", "Galaxy S25 Ultra", msg, now = 12345L)
        assertNotNull(decoded)
        assertEquals("peer-1", decoded!!.peerId)
        assertEquals("Galaxy S25 Ultra", decoded.peerName)
        assertEquals(12345L, decoded.updatedAt)
        assertEquals(self, decoded.self)
        assertEquals(listOf(buds, watch), decoded.peripherals)
    }

    @Test
    fun mergePeripheralsPrefersPushedAndDeduplicatesByName() {
        val native = listOf(
            ConnectedDevicesProtocol.Entry(ConnectedDevicesProtocol.Kind.Headphones, "Galaxy Buds4 Pro", 70),
            ConnectedDevicesProtocol.Entry(ConnectedDevicesProtocol.Kind.Mouse, "MX Master 3S", 55),
        )
        val pushed = listOf(
            ConnectedDevicesProtocol.Entry(
                ConnectedDevicesProtocol.Kind.Earbuds,
                "galaxy buds4 pro",
                72,
                ears = 72 to 74,
                casePercent = 84,
            ),
            ConnectedDevicesProtocol.Entry(ConnectedDevicesProtocol.Kind.Watch, "Galaxy Watch7", 88),
        )

        val merged = ConnectedDevicesProtocol.mergePeripherals(native, pushed)
        assertEquals(3, merged.size)
        assertEquals(ConnectedDevicesProtocol.Kind.Earbuds, merged[0].kind)
        assertEquals(72 to 74, merged[0].ears)
        assertEquals(84, merged[0].casePercent)
        assertEquals("Galaxy Watch7", merged[1].name)
        assertEquals("MX Master 3S", merged[2].name)
    }

    @Test
    fun bridgePushRoundTripAndEmptyRejection() {
        val self = ConnectedDevicesProtocol.Entry(ConnectedDevicesProtocol.Kind.Tablet, "Tab S11", 64)
        val json = ConnectedDevicesProtocol.encodeBridgePush(self, emptyList())
        val parsed = ConnectedDevicesProtocol.decodeBridgePush(json)
        assertNotNull(parsed)
        assertEquals(self, parsed!!.first)
        assertTrue(parsed.second.isEmpty())

        assertNull(ConnectedDevicesProtocol.decodeBridgePush("{}"))
        assertNull(ConnectedDevicesProtocol.decodeBridgePush("not-json"))
    }

    @Test
    fun mergePeripheralsKeepsWatchAndStandaloneCaseWhileRefreshingStaleBudsPercent() {
        val native = listOf(
            ConnectedDevicesProtocol.Entry(ConnectedDevicesProtocol.Kind.Headphones, "Francesco's Buds4 Pro", 55),
        )
        val pushed = listOf(
            ConnectedDevicesProtocol.Entry(
                ConnectedDevicesProtocol.Kind.Earbuds,
                "Francesco's Buds4 Pro",
                60,
                ears = 60 to 60,
                casePercent = 84,
            ),
            ConnectedDevicesProtocol.Entry(ConnectedDevicesProtocol.Kind.Watch, "Francesco's Watch7", 97),
            ConnectedDevicesProtocol.Entry(ConnectedDevicesProtocol.Kind.Case, "Other Buds", 72, casePercent = 72),
        )

        val merged = ConnectedDevicesProtocol.mergePeripherals(native, pushed, pushedIsRecent = false)
        assertEquals(3, merged.size)
        assertEquals(ConnectedDevicesProtocol.Kind.Earbuds, merged[0].kind)
        assertEquals(55, merged[0].percent)
        assertEquals(84, merged[0].casePercent)
        assertEquals("Francesco's Watch7", merged[1].name)
        assertEquals(97, merged[1].percent)
        assertEquals(ConnectedDevicesProtocol.Kind.Case, merged[2].kind)
        assertEquals("Other Buds", merged[2].name)
        assertEquals(72, merged[2].percent)
    }

    @Test
    fun freshnessWindowRespectsMaxAge() {
        val now = 1_000_000L
        assertTrue(ConnectedDevicesProtocol.isFresh(now - 60_000L, now))
        assertFalse(ConnectedDevicesProtocol.isFresh(now - ConnectedDevicesProtocol.MAX_SNAPSHOT_AGE_MS - 1L, now))
        assertFalse(ConnectedDevicesProtocol.isFresh(0L, now))
    }
}
