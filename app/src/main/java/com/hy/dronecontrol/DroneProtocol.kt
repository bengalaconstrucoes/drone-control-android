package com.hy.dronecontrol

import kotlin.math.roundToInt

object DroneProtocol {
    const val DRONE_IP = "192.168.100.1"
    const val UDP_PORT = 19798
    const val TCP_PORT = 4646
    const val CMD_BIND_APP_UDP = 89
    const val CMD_IMG_RC_CAPTURE = 97
    const val CMD_VID_RC_START = 98
    const val CMD_VID_RC_STOP = 99
    const val CMD_GET_VIDOE_STATUS = 100

    // Limites reais do protocolo de waypoint (libmain.so, nativeGetFlySendWayPointData):
    // altitude em 5 bits (1..31 m), velocidade * 10 em 7 bits (ate 12,7 m/s),
    // numero do waypoint em 12 bits (0..4095) e tempo de hover em 8 bits.
    // O FlyControlManager original envia no maximo 31 pontos por lote.
    const val MAX_WAYPOINTS = 31
    const val MAX_WAYPOINT_INDEX = 4095
    const val MIN_WAYPOINT_ALT = 1
    const val MAX_WAYPOINT_ALT = 31
    const val MAX_WAYPOINT_SPEED = 12.0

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

    // Empacotamento confirmado no disassembly de nativeGetFlySendWayPointData:
    // packed = (time & 0xFF) << 24 | (speed*10 & 0x7F) << 17 | (num & 0xFFF) << 5 | (alt & 0x1F).
    // Em vez de mascarar valores invalidos silenciosamente, rejeita fora da faixa.
    fun waypointBody(lat: Double, lon: Double, idx: Int, alt: Int, speed: Double, hoverTime: Int = 0): ByteArray {
        require(lat in -90.0..90.0) { "latitude invalida: $lat" }
        require(lon in -180.0..180.0) { "longitude invalida: $lon" }
        require(alt in MIN_WAYPOINT_ALT..MAX_WAYPOINT_ALT) { "altitude do waypoint fora da faixa ($MIN_WAYPOINT_ALT a $MAX_WAYPOINT_ALT m): $alt" }
        require(idx in 0..MAX_WAYPOINT_INDEX) { "indice do waypoint fora da faixa: $idx" }
        require(hoverTime in 0..255) { "tempo de hover fora da faixa: $hoverTime" }
        val speedI = (speed * 10.0).roundToInt()
        require(speed in 0.1..MAX_WAYPOINT_SPEED && speedI in 1..127) {
            "velocidade fora da faixa (ate $MAX_WAYPOINT_SPEED m/s): $speed"
        }
        val latI = (lat * 1e7).roundToInt()
        val lonI = (lon * 1e7).roundToInt()
        val altI = alt and 0x1F
        val numI = idx and 0xFFF
        val timeI = hoverTime and 0xFF
        val packed = (timeI shl 24) or ((speedI and 0x7F) shl 17) or (numI shl 5) or altI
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

    // Envelope dos comandos de controle A9 (FlySendRunnable, VisionType=0 ->
    // HandFollowPkt). Header de 19 bytes + dataA9 (17 bytes) = 36 bytes.
    // Layout de HyFollowHeader.getByte():
    //   [magic, type, pkt_offs=19, pkt_len=17, roll=22, pitch=23, thro=24,
    //    yaw=25, chk_offs=20, chk_type=BCC(0), chk_len=15, SX i16, SY i16,
    //    EX i16, EY i16] (LE nos i16), seguido dos bytes de dataA9.
    fun followPacket(
        dataA9: ByteArray,
        type: Int = 3,
        sx: Int = 0,
        sy: Int = 0,
        ex: Int = 0,
        ey: Int = 0
    ): ByteArray {
        require(dataA9.size >= 3) { "dataA9 curto demais" }
        val hdr = ByteArray(19)
        hdr[0] = 0x48
        hdr[1] = type.toByte()
        hdr[2] = 19
        hdr[3] = dataA9.size.toByte()
        hdr[4] = 22
        hdr[5] = 23
        hdr[6] = 24
        hdr[7] = 25
        hdr[8] = 20
        hdr[9] = 0 // ChkType.BCC
        hdr[10] = (dataA9.size - 2).toByte()
        hdr[11] = (sx and 0xFF).toByte()
        hdr[12] = ((sx shr 8) and 0xFF).toByte()
        hdr[13] = (sy and 0xFF).toByte()
        hdr[14] = ((sy shr 8) and 0xFF).toByte()
        hdr[15] = (ex and 0xFF).toByte()
        hdr[16] = ((ex shr 8) and 0xFF).toByte()
        hdr[17] = (ey and 0xFF).toByte()
        hdr[18] = ((ey shr 8) and 0xFF).toByte()
        return hdr + dataA9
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

    // Os pacotes de telemetria usam: [0x58, tipo, len, payload(len), checksum].
    // O checksum e o XOR dos bytes 1..fim (tudo menos o 0x58), ou seja,
    // XOR(bytes[1..total-1]) == 0. Confirmado nos RawData.logbin do HfunPro.
    private fun validChecksum(d: ByteArray, off: Int, total: Int): Boolean {
        var x = 0
        for (k in 1 until total) x = x xor u8(d, off + k)
        return x == 0
    }

    // Extrai pacotes validos de um datagrama. Um mesmo datagrama pode conter
    // varios pacotes concatenados; bytes invalidos/corrompidos sao ignorados.
    data class ParseResult(
        val packets: List<ByteArray>,
        val rejectedBytes: Int,
        val crcErrors: Int
    )

    fun parsePackets(data: ByteArray): List<ByteArray> = parse(data).packets

    fun parse(data: ByteArray): ParseResult {
        val out = ArrayList<ByteArray>(1)
        var i = 0
        var crcErrors = 0
        while (i + 3 < data.size) {
            if (u8(data, i) != 0x58) {
                i++
                continue
            }
            val len = u8(data, i + 2)
            val total = len + 4
            if (i + total > data.size) break
            if (validChecksum(data, i, total)) {
                out.add(data.copyOfRange(i, i + total))
                i += total
            } else {
                crcErrors++
                i++
            }
        }
        val used = out.sumOf { it.size }
        return ParseResult(out, (data.size - used).coerceAtLeast(0), crcErrors)
    }

    // Decodifica um pacote de telemetria (magic 0x58) no estado recebido.
    // Retorna true quando a posicao GPS foi atualizada.
    // Confirmado com o RawData.logbin do app original HfunPro 1.5.75:
    //   140 (0x8C) GPS: lon int32 em 3..6, lat int32 em 7..10 (x1e7);
    //              data[14]/20 = velocidade horizontal (m/s); data[15]/10 = velocidade vertical.
    //   139 (0x8B) atitude: roll/pitch/yaw int16 em 3/5/7 (graus x100).
    //    63 (0x3F) bateria: data[11]/10 = volts; data[12] >> 3 = satelites; data[15] = altura (m).
    //   156 (0x9C) distancia e altura: data[15..16] u16 = distancia (m); data[19] = altura (m).
    //   157 (0x9D) GPS alternativo (mesmo layout de lat/lon do 0x8C).
    fun applyPacket(data: ByteArray, t: Telemetry): Boolean {
        if (data.size < 4 || u8(data, 0) != 0x58) return false
        val type = u8(data, 1)
        val len = u8(data, 2)
        if (data.size != len + 4) return false
        if (!validChecksum(data, 0, data.size)) return false
        when (type) {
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
            157 -> {
                if (data.size < 11) return false
                val lon = i32le(data, 3) / 1e7
                val lat = i32le(data, 7) / 1e7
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
