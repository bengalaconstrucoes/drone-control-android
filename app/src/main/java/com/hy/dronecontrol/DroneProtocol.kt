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

    fun frame(body: ByteArray, type: Int = 0): ByteArray {
        val len = body.size
        val hdr = byteArrayOf(0x48, type.toByte(), 4, len.toByte())
        val crc = crc16Itu(body)
        val crcBytes = byteArrayOf((crc and 0xFF).toByte(), ((crc shr 8) and 0xFF).toByte())
        return hdr + body + crcBytes
    }

    // Layout provável dos 16 bytes do waypoint (confirmar com captura real).
    fun waypointBody(lat: Double, lon: Double, idx: Int, alt: Int, speed: Double): ByteArray {
        val latI = (lat * 1e7).toInt()
        val lonI = (lon * 1e7).toInt()
        val buf = ByteArray(16)
        // lat (4 bytes LE)
        buf[0] = (latI and 0xFF).toByte()
        buf[1] = ((latI shr 8) and 0xFF).toByte()
        buf[2] = ((latI shr 16) and 0xFF).toByte()
        buf[3] = ((latI shr 24) and 0xFF).toByte()
        // lon (4 bytes LE)
        buf[4] = (lonI and 0xFF).toByte()
        buf[5] = ((lonI shr 8) and 0xFF).toByte()
        buf[6] = ((lonI shr 16) and 0xFF).toByte()
        buf[7] = ((lonI shr 24) and 0xFF).toByte()
        // alt (2 bytes LE)
        buf[8] = (alt and 0xFF).toByte()
        buf[9] = ((alt shr 8) and 0xFF).toByte()
        // wait (2 bytes LE) = 0
        buf[10] = 0
        buf[11] = 0
        // speed (2 bytes LE) x10
        val sp = (speed * 10).toInt()
        buf[12] = (sp and 0xFF).toByte()
        buf[13] = ((sp shr 8) and 0xFF).toByte()
        // reserved (2 bytes)
        buf[14] = 0
        buf[15] = 0
        return buf
    }

    // Lote de waypoints: 4 bytes header (count + offset) + 16 bytes por ponto.
    fun waypointBatch(points: List<Pair<Double, Double>>, startIdx: Int, alt: Int, speed: Double): ByteArray {
        val buf = ByteArray(4 + points.size * 16)
        buf[0] = (points.size and 0xFF).toByte()
        buf[1] = ((startIdx shr 0) and 0xFF).toByte()
        buf[2] = ((startIdx shr 8) and 0xFF).toByte()
        buf[3] = 0
        for (i in points.indices) {
            val wb = waypointBody(points[i].first, points[i].second, startIdx + i, alt, speed)
            System.arraycopy(wb, 0, buf, 4 + i * 16, 16)
        }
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
