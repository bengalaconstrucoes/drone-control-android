package com.hy.dronecontrol

object DroneProtocol {
    const val DRONE_IP = "192.168.100.1"
    const val UDP_PORT = 19798
    const val TCP_PORT = 4646
    const val CMD_BIND_APP_UDP = 89
    const val CMD_IMG_RC_CAPTURE = 97
    const val MAX_WAYPOINTS = 31

    fun crc16Itu(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF shl 8)
            for (i in 0 until 8) {
                crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xFFFF
            }
        }
        return crc
    }

    fun frame(body: ByteArray, type: Int = 0, crc: Boolean = false): ByteArray {
        val len = body.size
        val hdr = byteArrayOf(0x48, type.toByte(), 4, len.toByte())
        return if (crc) hdr + body + byteArrayOf((crc16Itu(body) and 0xFF).toByte(), ((crc16Itu(body) shr 8) and 0xFF).toByte()) else hdr + body
    }

    // Formato real dos 16 bytes do waypoint (confirmado via disassembly de libmain.so).
    fun waypointBody(lat: Double, lon: Double, idx: Int, alt: Int, speed: Double, hoverTime: Int = 0): ByteArray {
        val latI = (lat * 1e7).toInt()
        val lonI = (lon * 1e7).toInt()
        val speedI = (speed * 10).toInt()
        val altI = alt and 0x1F
        val numI = idx and 0xFFF
        val timeI = hoverTime and 0xFF
        val packed = (timeI shl 24) or (speedI shl 17) or (numI shl 5) or altI
        val buf = ByteArray(16)
        buf[0] = 0x68.toByte()
        buf[1] = 0x04.toByte()
        buf[2] = 0x0C.toByte()
        // lon (4 bytes LE)
        buf[3] = (lonI and 0xFF).toByte()
        buf[4] = ((lonI shr 8) and 0xFF).toByte()
        buf[5] = ((lonI shr 16) and 0xFF).toByte()
        buf[6] = ((lonI shr 24) and 0xFF).toByte()
        // lat (4 bytes LE)
        buf[7] = (latI and 0xFF).toByte()
        buf[8] = ((latI shr 8) and 0xFF).toByte()
        buf[9] = ((latI shr 16) and 0xFF).toByte()
        buf[10] = ((latI shr 24) and 0xFF).toByte()
        // packed (4 bytes LE)
        buf[11] = (packed and 0xFF).toByte()
        buf[12] = ((packed shr 8) and 0xFF).toByte()
        buf[13] = ((packed shr 16) and 0xFF).toByte()
        buf[14] = ((packed shr 24) and 0xFF).toByte()
        // checksum: XOR de bytes 0-14, depois XOR com 8
        var chk = 0
        for (i in 0 until 15) chk = chk xor (buf[i].toInt() and 0xFF)
        chk = chk xor 8
        buf[15] = (chk and 0xFF).toByte()
        return buf
    }

    fun cameraCommand(cmd: Int): ByteArray {
        val buf = ByteArray(4)
        buf[0] = (cmd and 0xFF).toByte()
        buf[1] = 0
        buf[2] = 0
        buf[3] = 0
        return buf
    }
}
