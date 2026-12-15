package com.hy.dronecontrol

object DroneProtocol {
    const val DRONE_IP = "192.168.100.1"
    const val UDP_PORT = 19798
    const val TCP_PORT = 4646
    const val CMD_BIND_APP_UDP = 89
    const val CMD_IMG_RC_CAPTURE = 97
    const val CMD_VID_RC_START = 98
    const val CMD_VID_RC_STOP = 99
    const val CMD_GET_VIDOE_STATUS = 100
    const val MAX_WAYPOINTS = 31

    // Estado da telemetria decodificada dos pacotes do drone.
    data class Telemetry(
        var lat: Double? = null,
        var lon: Double? = null,
        var altM: Double? = null,
        var yawDeg: Double? = null,
        var rollDeg: Double? = null,
        var pitchDeg: Double? = null,
        var speedH: Double? = null,
        var speedV: Double? = null,
        var voltage: Double? = null,
        var satellites: Int? = null,
        var distanceM: Int? = null
    )

    fun crc16Itu(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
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
        buf[3] = (lonI and 0xFF).toByte()
        buf[4] = ((lonI shr 8) and 0xFF).toByte()
        buf[5] = ((lonI shr 16) and 0xFF).toByte()
        buf[6] = ((lonI shr 24) and 0xFF).toByte()
        buf[7] = (latI and 0xFF).toByte()
        buf[8] = ((latI shr 8) and 0xFF).toByte()
        buf[9] = ((latI shr 16) and 0xFF).toByte()
        buf[10] = ((latI shr 24) and 0xFF).toByte()
        buf[11] = (packed and 0xFF).toByte()
        buf[12] = ((packed shr 8) and 0xFF).toByte()
        buf[13] = ((packed shr 16) and 0xFF).toByte()
        buf[14] = ((packed shr 24) and 0xFF).toByte()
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

    private fun u8(d: ByteArray, off: Int): Int = d[off].toInt() and 0xFF

    private fun i16le(d: ByteArray, off: Int): Int =
        u8(d, off) or (d[off + 1].toInt() shl 8)

    private fun u16le(d: ByteArray, off: Int): Int = i16le(d, off) and 0xFFFF

    private fun i32le(d: ByteArray, off: Int): Int =
        u8(d, off) or (u8(d, off + 1) shl 8) or (u8(d, off + 2) shl 16) or (u8(d, off + 3) shl 24)

    // Decodifica um pacote de telemetria (magic 0x58) no estado recebido.
    // Retorna true quando a posicao GPS foi atualizada.
    // Confirmado com o RawData.logbin do app original HfunPro 1.5.75:
    //   140 (0x8C) GPS: lon int32 em 3..6, lat int32 em 7..10 (x1e7);
    //              data[14]/20 = velocidade horizontal (m/s); data[15]/10 = velocidade vertical.
    //   139 (0x8B) atitude: roll/pitch/yaw int16 em 3/5/7 (graus x100).
    //    63 (0x3F) bateria: data[11]/10 = volts; data[12] >> 3 = satelites; data[15] = altura (m).
    //   156 (0x9C) distancia e altura: data[15..16] u16 = distancia (m); data[19] = altura (m).
    fun applyPacket(data: ByteArray, t: Telemetry): Boolean {
        if (data.size < 4 || u8(data, 0) != 0x58) return false
        when (u8(data, 1)) {
            140 -> {
                if (data.size < 16) return false
                val lon = i32le(data, 3) / 1e7
                val lat = i32le(data, 7) / 1e7
                t.speedH = u8(data, 14) / 20.0
                t.speedV = u8(data, 15) / 10.0
                if (lat in -90.0..90.0 && lon in -180.0..180.0 && (lat != 0.0 || lon != 0.0)) {
                    t.lat = lat
                    t.lon = lon
                    return true
                }
            }
            139 -> {
                if (data.size < 9) return false
                t.rollDeg = i16le(data, 3) / 100.0
                t.pitchDeg = i16le(data, 5) / 100.0
                t.yawDeg = i16le(data, 7) / 100.0
            }
            63 -> {
                if (data.size < 16) return false
                t.voltage = u8(data, 11) / 10.0
                t.satellites = u8(data, 12) shr 3
                t.altM = u8(data, 15).toDouble()
            }
            156 -> {
                if (data.size < 20) return false
                t.distanceM = u16le(data, 15)
                t.altM = u8(data, 19).toDouble()
            }
        }
        return false
    }
}
