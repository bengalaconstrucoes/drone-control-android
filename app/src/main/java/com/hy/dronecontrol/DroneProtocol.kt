package com.hy.dronecontrol

import java.nio.ByteBuffer
import java.nio.ByteOrder

object DroneProtocol {
    const val DRONE_IP = "192.168.100.1"
    const val UDP_PORT = 19798
    const val TCP_PORT = 4646
    const val MAGIC: Byte = 0x48
    const val MAX_POINTS_PER_BATCH = 31

    const val PKT_REGULAR = 0
    const val PKT_CTRL = 1
    const val PKT_BODY_FOLLOW = 2
    const val PKT_HAND_FOLLOW = 3

    fun frame(body: ByteArray, pktType: Int = PKT_REGULAR, offset: Int = 4): ByteArray {
        require(body.size <= 255)
        val out = ByteArray(4 + body.size)
        out[0] = MAGIC
        out[1] = pktType.toByte()
        out[2] = offset.toByte()
        out[3] = body.size.toByte()
        System.arraycopy(body, 0, out, 4, body.size)
        return out
    }

    fun waypointBody(lat: Double, lon: Double, number: Int, altitude: Int, speed: Double, hover: Int = 0): ByteArray {
        val latI = (lat * 1e7).toLong().toInt()
        val lonI = (lon * 1e7).toLong().toInt()
        val buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(lonI)
        buf.putInt(latI)
        buf.putShort(number.coerceIn(0, 65535).toShort())
        buf.putShort(altitude.coerceIn(0, 65535).toShort())
        buf.putShort((speed * 10).toInt().coerceIn(0, 65535).toShort())
        buf.putShort(hover.coerceIn(0, 65535).toShort())
        return buf.array()
    }

    fun crc16Itu(data: ByteArray, crc: Int = 0): Int {
        var c = crc
        for (b in data) {
            c = c xor (b.toInt() and 0xFF shl 8)
            repeat(8) {
                c = if (c and 0x8000 != 0) ((c shl 1) xor 0x1021) and 0xFFFF else (c shl 1) and 0xFFFF
            }
        }
        return c
    }

    fun cameraCommand(cmdNumber: Int, param: Int = 0): ByteArray {
        val json = "{\"CMD\":$cmdNumber,\"PARAM\":$param}"
        return json.toByteArray(Charsets.UTF_8)
    }

    // CMD_IMG_RC_CAPTURE = 97 (index in CONFIG)
    const val CMD_IMG_RC_CAPTURE = 97
}
