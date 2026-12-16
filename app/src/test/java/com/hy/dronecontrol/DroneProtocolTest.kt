package com.hy.dronecontrol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * Testes de contrato do protocolo do drone.
 *
 * Estes testes travam o layout dos pacotes que foram confirmados no
 * disassembly da libmain.so e nos RawData.logbin do app original. Se algum
 * deles quebrar, o app deixa de conversar com o drone.
 */
class DroneProtocolTest {

    // ---------------------------------------------------------------- helpers

    /** Monta um pacote de telemetria [0x58, tipo, len, payload..., checksum]. */
    private fun telemetryPacket(type: Int, payload: ByteArray): ByteArray {
        val total = payload.size + 4
        val b = ByteArray(total)
        b[0] = 0x58
        b[1] = type.toByte()
        b[2] = payload.size.toByte()
        payload.copyInto(b, 3)
        var x = 0
        for (k in 1 until total - 1) x = x xor (b[k].toInt() and 0xFF)
        b[total - 1] = x.toByte()
        return b
    }

    private fun le32(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte()
    )

    private fun le16(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun payload(vararg parts: ByteArray): ByteArray {
        var size = 0
        for (p in parts) size += p.size
        val out = ByteArray(size)
        var off = 0
        for (p in parts) {
            p.copyInto(out, off)
            off += p.size
        }
        return out
    }

    private fun zeros(n: Int) = ByteArray(n)

    // ---------------------------------------------------------------- CRC/frame

    @Test
    fun crc16ItuMatchesXmodemCheckValue() {
        // CRC-16/XMODEM check value para "123456789".
        assertEquals(0x31C3, DroneProtocol.crc16Itu("123456789".toByteArray(Charsets.US_ASCII)))
        assertEquals(0, DroneProtocol.crc16Itu(ByteArray(0)))
    }

    @Test
    fun frameWithoutCrcHasFourByteHeader() {
        val body = byteArrayOf(1, 2, 3)
        val f = DroneProtocol.frame(body)
        assertArrayEquals(byteArrayOf(0x48, 0, 4, 3, 1, 2, 3), f)
        assertEquals(7, f.size)
    }

    @Test
    fun frameWithCrcAppendsLittleEndianChecksum() {
        val body = "123456789".toByteArray(Charsets.US_ASCII)
        val f = DroneProtocol.frame(body, type = 7, crc = true)
        assertEquals(4 + body.size + 2, f.size)
        assertEquals(0x48, f[0].toInt() and 0xFF)
        assertEquals(7, f[1].toInt() and 0xFF)
        assertEquals(4, f[2].toInt() and 0xFF)
        assertEquals(body.size, f[3].toInt() and 0xFF)
        assertEquals(0xC3, f[4 + body.size].toInt() and 0xFF)
        assertEquals(0x31, f[4 + body.size + 1].toInt() and 0xFF)
    }

    // ---------------------------------------------------------------- waypoint

    @Test
    fun waypointBodyIsSixteenBytesWithPackedFields() {
        val lat = -23.55052
        val lon = -46.63331
        val body = DroneProtocol.waypointBody(lat, lon, idx = 7, alt = 25, speed = 4.5, hoverTime = 3)

        assertEquals(16, body.size)
        assertEquals(0x68, body[0].toInt() and 0xFF)
        assertEquals(0x04, body[1].toInt() and 0xFF)
        assertEquals(0x0C, body[2].toInt() and 0xFF)

        val lonI = (lon * 1e7).roundToInt()
        val latI = (lat * 1e7).roundToInt()
        assertEquals(lonI and 0xFF, body[3].toInt() and 0xFF)
        assertEquals((lonI shr 8) and 0xFF, body[4].toInt() and 0xFF)
        assertEquals((lonI shr 16) and 0xFF, body[5].toInt() and 0xFF)
        assertEquals((lonI shr 24) and 0xFF, body[6].toInt() and 0xFF)
        assertEquals(latI and 0xFF, body[7].toInt() and 0xFF)
        assertEquals((latI shr 8) and 0xFF, body[8].toInt() and 0xFF)
        assertEquals((latI shr 16) and 0xFF, body[9].toInt() and 0xFF)
        assertEquals((latI shr 24) and 0xFF, body[10].toInt() and 0xFF)

        // packed = (time << 24) | (speed*10 << 17) | (num << 5) | alt
        val packed = (3 shl 24) or ((45 and 0x7F) shl 17) or (7 shl 5) or 25
        assertEquals(packed and 0xFF, body[11].toInt() and 0xFF)
        assertEquals((packed shr 8) and 0xFF, body[12].toInt() and 0xFF)
        assertEquals((packed shr 16) and 0xFF, body[13].toInt() and 0xFF)
        assertEquals((packed shr 24) and 0xFF, body[14].toInt() and 0xFF)

        // XOR dos 15 primeiros bytes XOR 8.
        var chk = 8
        for (i in 0 until 15) chk = chk xor (body[i].toInt() and 0xFF)
        assertEquals(chk and 0xFF, body[15].toInt() and 0xFF)
    }

    @Test(expected = IllegalArgumentException::class)
    fun waypointBodyRejectsAltitudeAboveProtocolLimit() {
        DroneProtocol.waypointBody(-23.5, -46.6, 0, 32, 5.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun waypointBodyRejectsAltitudeBelowOneMeter() {
        DroneProtocol.waypointBody(-23.5, -46.6, 0, 0, 5.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun waypointBodyRejectsSpeedAboveLimit() {
        DroneProtocol.waypointBody(-23.5, -46.6, 0, 25, 12.5)
    }

    @Test(expected = IllegalArgumentException::class)
    fun waypointBodyRejectsInvalidLatitude() {
        DroneProtocol.waypointBody(-91.0, -46.6, 0, 25, 5.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun waypointBodyRejectsNegativeIndex() {
        DroneProtocol.waypointBody(-23.5, -46.6, -1, 25, 5.0)
    }

    // ---------------------------------------------------------------- parse

    @Test
    fun parseExtractsSingleValidPacket() {
        val p = telemetryPacket(63, payload(zeros(8), byteArrayOf(0x50), byteArrayOf(0x2F)))
        val r = DroneProtocol.parse(p)
        assertEquals(1, r.packets.size)
        assertArrayEquals(p, r.packets[0])
        assertEquals(0, r.crcErrors)
        assertEquals(0, r.rejectedBytes)
    }

    @Test
    fun parseExtractsConcatenatedPackets() {
        val a = telemetryPacket(139, payload(zeros(3), le16(1234), le16(-567), le16(9000)))
        val b = telemetryPacket(63, payload(zeros(9), byteArrayOf(0x50), zeros(3)))
        val r = DroneProtocol.parse(a + b)
        assertEquals(2, r.packets.size)
        assertArrayEquals(a, r.packets[0])
        assertArrayEquals(b, r.packets[1])
        assertEquals(0, r.crcErrors)
        assertEquals(0, r.rejectedBytes)
    }

    @Test
    fun parseIgnoresGarbagePrefixAndCountsRejectedBytes() {
        val p = telemetryPacket(63, payload(zeros(9), byteArrayOf(0x50), zeros(3)))
        val data = byteArrayOf(0x00, 0x02, 0x13) + p
        val r = DroneProtocol.parse(data)
        assertEquals(1, r.packets.size)
        assertArrayEquals(p, r.packets[0])
        assertEquals(3, r.rejectedBytes)
    }

    @Test
    fun parseCountsChecksumErrorsAndKeepsLooking() {
        val good = telemetryPacket(63, payload(zeros(9), byteArrayOf(0x50), zeros(3)))
        val bad = good.copyOf()
        bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 0xFF).toByte()
        val r = DroneProtocol.parse(bad + good)
        assertEquals(1, r.packets.size)
        assertArrayEquals(good, r.packets[0])
        assertEquals(1, r.crcErrors)
    }

    @Test
    fun parseEmptyOrTooShortReturnsNothing() {
        assertTrue(DroneProtocol.parse(ByteArray(0)).packets.isEmpty())
        assertTrue(DroneProtocol.parse(byteArrayOf(0x58, 63)).packets.isEmpty())
        assertTrue(DroneProtocol.parsePackets(byteArrayOf(1, 2, 3, 4, 5)).isEmpty())
    }

    // ---------------------------------------------------------------- telemetria

    @Test
    fun applyPacket140DecodesGpsSpeed() {
        val lat = -23.55052
        val lon = -46.63331
        val p = telemetryPacket(
            140,
            payload(le32((lon * 1e7).toInt()), le32((lat * 1e7).toInt()), zeros(3), byteArrayOf(100, 30))
        )
        val t = DroneProtocol.Telemetry()
        assertTrue(DroneProtocol.applyPacket(p, t))
        assertEquals(lat, t.lat!!, 1e-6)
        assertEquals(lon, t.lon!!, 1e-6)
        assertEquals(5.0, t.speedH!!, 1e-9) // 100 / 20
        assertEquals(3.0, t.speedV!!, 1e-9) // 30 / 10
    }

    @Test
    fun applyPacket139DecodesAttitude() {
        val p = telemetryPacket(139, payload(le16(1234), le16(-567), le16(9000)))
        val t = DroneProtocol.Telemetry()
        assertFalse(DroneProtocol.applyPacket(p, t))
        assertEquals(12.34, t.rollDeg!!, 1e-9)
        assertEquals(-5.67, t.pitchDeg!!, 1e-9)
        assertEquals(90.0, t.yawDeg!!, 1e-9)
    }

    @Test
    fun applyPacket63DecodesBatterySatellitesAltitude() {
        // voltage = data[11]/10; sat = data[12] >> 3; alt = data[15]
        val p = telemetryPacket(
            63,
            payload(zeros(8), byteArrayOf(0x7B), byteArrayOf(0x48), zeros(2), byteArrayOf(0x26))
        )
        val t = DroneProtocol.Telemetry()
        assertFalse(DroneProtocol.applyPacket(p, t))
        assertEquals(12.3, t.voltage!!, 1e-9)
        assertEquals(9, t.satellites) // 0x48 = 72; 72 >> 3 = 9
        assertEquals(38.0, t.altM!!, 1e-9)
    }

    @Test
    fun applyPacket156DecodesDistanceAndAltitude() {
        val p = telemetryPacket(156, payload(zeros(12), le16(321), zeros(2), byteArrayOf(40)))
        val t = DroneProtocol.Telemetry()
        assertFalse(DroneProtocol.applyPacket(p, t))
        assertEquals(321, t.distanceM)
        assertEquals(40.0, t.altM!!, 1e-9)
    }

    @Test
    fun applyPacket157DecodesAlternativeGps() {
        val lat = -23.55052
        val lon = -46.63331
        val p = telemetryPacket(157, payload(le32((lon * 1e7).toInt()), le32((lat * 1e7).toInt()), byteArrayOf(0)))
        val t = DroneProtocol.Telemetry()
        assertTrue(DroneProtocol.applyPacket(p, t))
        assertEquals(lat, t.lat!!, 1e-6)
        assertEquals(lon, t.lon!!, 1e-6)
    }

    @Test
    fun applyPacketRejectsBadChecksumAndWrongMagic() {
        val good = telemetryPacket(139, payload(le16(1), le16(2), le16(3)))
        val bad = good.copyOf()
        bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 0x01).toByte()
        val t = DroneProtocol.Telemetry()
        assertFalse(DroneProtocol.applyPacket(bad, t))

        val wrongMagic = good.copyOf()
        wrongMagic[0] = 0x47
        assertFalse(DroneProtocol.applyPacket(wrongMagic, t))

        assertFalse(DroneProtocol.applyPacket(ByteArray(2), t))
    }

    @Test
    fun applyPacketIgnoresZeroCoordinates() {
        val p = telemetryPacket(140, payload(le32(0), le32(0), zeros(2), byteArrayOf(0, 0)))
        val t = DroneProtocol.Telemetry()
        assertFalse(DroneProtocol.applyPacket(p, t))
        assertEquals(0.0, t.speedH!!, 1e-9)
    }
}
