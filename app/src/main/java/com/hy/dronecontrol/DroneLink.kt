package com.hy.dronecontrol

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import org.libsdl.app.FlySendInfo
import org.libsdl.app.SDLActivity

class DroneLink {
    @Volatile var onPacket: ((ByteArray) -> Unit)? = null
    @Volatile var onProgress: ((Int, Int) -> Unit)? = null
    @Volatile var onStatus: ((String) -> Unit)? = null
    @Volatile var isOpen: Boolean = false
        private set
    @Volatile var hasTelemetry: Boolean = false
        private set

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var recvThread: Thread? = null
    @Volatile private var watchdogThread: Thread? = null
    @Volatile private var lastPacketMs = 0L
    private val sendLock = Any()
    private val cameraLock = Any()

    // Estatisticas para diagnostico (heartbeat e pacote de logs).
    private val typeCounts = ConcurrentHashMap<Int, Int>()
    @Volatile private var totalPackets = 0L
    @Volatile private var totalBytes = 0L
    @Volatile private var crcErrors = 0L
    @Volatile private var sendErrors = 0L
    @Volatile private var signalLost = false

    @Volatile private var rthThread: Thread? = null
    @Volatile private var rthActive = false
    private val rthLock = Any()

    @Synchronized
    fun open() {
        if (isOpen) return
        var s: DatagramSocket? = null
        try {
            s = DatagramSocket(null)
            s.reuseAddress = true
            s.bind(InetSocketAddress(9961))
        } catch (e: Exception) {
            Logger.log("UDP", "bind 9961 falhou: $e; tentando porta efemera")
            try { s?.close() } catch (_: Exception) { }
            s = null
            try {
                // O app original tambem usa porta local efemera e registra o
                // app no drone com CMD_BIND_APP_UDP (89).
                s = DatagramSocket(null)
                s.reuseAddress = true
                s.bind(InetSocketAddress(0))
            } catch (e2: Exception) {
                Logger.log("UDP", "bind porta efemera falhou: $e2")
                onStatus?.invoke("Erro: falha ao abrir UDP")
                try { s?.close() } catch (_: Exception) { }
                return
            }
        }
        val ds = s ?: return
        ds.soTimeout = 1000
        socket = ds
        hasTelemetry = false
        isOpen = true
        lastPacketMs = 0L
        totalPackets = 0L
        totalBytes = 0L
        crcErrors = 0L
        sendErrors = 0L
        signalLost = false
        typeCounts.clear()
        recvThread = Thread({ receiveLoop(ds) }, "udp-rx").apply {
            isDaemon = true
            start()
        }
        watchdogThread = Thread({
            var lastStats = System.currentTimeMillis()
            while (isOpen) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
                if (!isOpen) break
                val now = System.currentTimeMillis()
                val lp = lastPacketMs
                if (lp > 0 && now - lp > 12000 && !signalLost) {
                    signalLost = true
                    Logger.warn("SINAL", "sem pacotes do drone ha ${(now - lp) / 1000}s")
                    onStatus?.invoke("Sem sinal do drone")
                }
                if (now - lastStats >= 30000) {
                    lastStats = now
                    Logger.log("LINK", statsLine())
                }
            }
        }, "udp-watchdog").apply {
            isDaemon = true
            start()
        }
        val localPort = ds.localPort
        Logger.log("LINK", "UDP aberto na porta $localPort (drone ${DroneProtocol.DRONE_IP}:${DroneProtocol.UDP_PORT})")
        onStatus?.invoke("UDP aberto (porta $localPort), aguardando drone")
        Thread({
            try {
                Thread.sleep(200)
                if (isOpen) {
                    sendRaw(DroneProtocol.frame(DroneProtocol.cameraCommand(DroneProtocol.CMD_BIND_APP_UDP)))
                    Logger.log("UDP", "bind app enviado (porta local $localPort)")
                }
            } catch (e: Exception) {
                Logger.log("UDP", "bind app err: $e")
            }
        }, "udp-bind").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun close() {
        if (!isOpen && socket == null) return
        Logger.log("LINK", "fechando conexao: ${statsLine()}")
        isOpen = false
        hasTelemetry = false
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        try {
            recvThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        recvThread = null
        try {
            watchdogThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        watchdogThread = null
        val rt = rthThread
        try {
            rt?.join(1000)
        } catch (_: InterruptedException) {
        }
        rthThread = null
        synchronized(rthLock) { rthActive = false }
        lastPacketMs = 0L
        onStatus?.invoke("Desconectado")
    }

    private fun receiveLoop(s: DatagramSocket) {
        val buf = ByteArray(4096)
        while (isOpen && socket === s && !s.isClosed) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                s.receive(pkt)
                val data = buf.copyOf(pkt.length)
                lastPacketMs = System.currentTimeMillis()
                totalPackets++
                totalBytes += data.size
                if (signalLost) {
                    signalLost = false
                    Logger.log("SINAL", "pacotes voltaram (${data.size} bytes)")
                    onStatus?.invoke("Sinal restabelecido")
                }
                val wasConnected = hasTelemetry
                hasTelemetry = true
                if (!wasConnected) onStatus?.invoke("Drone conectado")
                logPacket(data)
                onPacket?.invoke(data)
            } catch (e: java.net.SocketTimeoutException) {
                // timeout normal
            } catch (e: Exception) {
                if (isOpen && socket === s) Logger.log("UDP", "recv err: $e")
                break
            }
        }
        // So mexe no estado compartilhado se ainda for a conexao atual
        // (evita que um recv antigo derrube uma conexao reaberta).
        if (socket === s) {
            val estavaAberto = isOpen
            isOpen = false
            socket = null
            if (estavaAberto) onStatus?.invoke("Desconectado")
        }
    }

    private fun logPacket(data: ByteArray) {
        val type = if (data.size > 1) data[1].toInt() and 0xFF else -1
        val n = typeCounts.merge(type, 1, Int::plus) ?: 1
        if (n <= 3) {
            Logger.log("UDP", "recv ${data.size} bytes type=$type ${Logger.hexString(data)}")
        } else if (n % 500 == 0) {
            Logger.log("UDP", "recv type=$type total=$n")
        }
    }

    /** Resumo de rede/telemetria para heartbeat, tela de logs e fechamento. */
    fun statsLine(): String {
        val lp = lastPacketMs
        val age = if (lp > 0) "${(System.currentTimeMillis() - lp) / 1000}s" else "-"
        val types = typeCounts.entries.sortedByDescending { it.value }.take(8)
            .joinToString(",") { "${it.key}:${it.value}" }
        return "rx=${totalPackets} bytes=${totalBytes} tipos=[$types] crcRuins=$crcErrors " +
            "envioFalhas=$sendErrors sinal=${if (signalLost) "perdido" else "ok"} ultimoPacote=$age"
    }

    fun reportCrcErrors(n: Int) {
        if (n > 0) crcErrors += n
    }

    fun lastPacketAgeMs(): Long {
        val lp = lastPacketMs
        return if (lp > 0) System.currentTimeMillis() - lp else -1
    }

    fun sendRaw(data: ByteArray): Boolean {
        synchronized(sendLock) {
            if (!isOpen || socket == null) return false
            val s = socket ?: return false
            return try {
                val pkt = DatagramPacket(
                    data, data.size,
                    InetAddress.getByName(DroneProtocol.DRONE_IP), DroneProtocol.UDP_PORT
                )
                s.send(pkt)
                if (data.size > 4 && (data[0].toInt() and 0xFF) == 0x48) {
                    Logger.log("UDP", "send ${data.size} bytes ${Logger.hexString(data)}")
                }
                true
            } catch (e: Exception) {
                sendErrors++
                Logger.logLimited("udp-send-err", "UDP", "send err: $e", 3000)
                false
            }
        }
    }

    // Envia waypoints um por vez (20 ms entre pontos), em lotes de no maximo
    // 31 pontos como o FlyControlManager original. O numero do waypoint e o
    // indice absoluto na missao (nao faz wrap silencioso em idx % 31).
    // Retorna quantos foram enviados.
    fun sendWaypoints(points: List<MissionPlanner.Waypoint>, delayMs: Long = 20): Int {
        if (!isOpen) {
            Logger.log("WP", "sendWaypoints ignorado: link fechado")
            onStatus?.invoke("Toque Conectar antes de enviar")
            return 0
        }
        val total = points.size
        if (total == 0) return 0
        if (total > DroneProtocol.MAX_WAYPOINT_INDEX + 1) {
            val msg = "Missao grande demais (max ${DroneProtocol.MAX_WAYPOINT_INDEX + 1} pontos)"
            Logger.log("WP", msg)
            onStatus?.invoke(msg)
            return 0
        }
        // Valida tudo antes de enviar o primeiro pacote.
        val bodies = ArrayList<ByteArray>(total)
        for ((idx, p) in points.withIndex()) {
            try {
                bodies.add(
                    DroneProtocol.waypointBody(
                        p.lat, p.lon, idx, p.alt.roundToInt(), p.speed
                    )
                )
            } catch (e: IllegalArgumentException) {
                val msg = "Waypoint ${idx + 1} invalido: ${e.message}"
                Logger.log("WP", msg)
                onStatus?.invoke(msg)
                return 0
            }
        }
        val batches = (total + DroneProtocol.MAX_WAYPOINTS - 1) / DroneProtocol.MAX_WAYPOINTS
        val first = points.first()
        Logger.log(
            "WP",
            "envio inicio: $total pontos, alt=${first.alt}m, vel=${first.speed}m/s, lotes=$batches"
        )
        val startedAt = System.currentTimeMillis()
        var sent = 0
        try {
            var batch = 0
            while (batch < batches) {
                if (!isOpen) break
                val start = batch * DroneProtocol.MAX_WAYPOINTS
                val end = minOf(start + DroneProtocol.MAX_WAYPOINTS, total)
                val batchStart = System.currentTimeMillis()
                if (batches > 1) {
                    val msg = "Enviando lote ${batch + 1}/$batches (${start + 1}-$end de $total)"
                    Logger.log("WP", msg)
                    onStatus?.invoke(msg)
                }
                for (idx in start until end) {
                    if (!isOpen) break
                    if (!sendRaw(DroneProtocol.frame(bodies[idx], 0, false))) {
                        Logger.error("WP", "falha ao enviar waypoint ${idx + 1}/$total")
                        return sent
                    }
                    if (!isOpen) break
                    sent++
                    onProgress?.invoke(sent, total)
                    if (idx < total - 1) Thread.sleep(delayMs)
                }
                Logger.log(
                    "WP",
                    "lote ${batch + 1}/$batches concluido em ${System.currentTimeMillis() - batchStart} ms (total $sent/$total)"
                )
                batch++
                if (batch < batches && isOpen) Thread.sleep(150)
            }
        } catch (_: InterruptedException) {
            Logger.warn("WP", "envio interrompido em $sent/$total")
        }
        val elapsed = System.currentTimeMillis() - startedAt
        Logger.log("WP", "envio fim: $sent/$total em $elapsed ms")
        if (sent < total) Logger.warn("WP", "envio incompleto: $sent de $total waypoints")
        return sent
    }

    private fun sendCameraCommand(cmd: Int, name: String) {
        synchronized(cameraLock) {
            if (cameraBusy) {
                Logger.log("TCP", "$name ignorado: comando de camera em andamento")
                return
            }
            cameraBusy = true
        }
        Thread({
            var sock: Socket? = null
            try {
                sock = Socket()
                sock.connect(InetSocketAddress(DroneProtocol.DRONE_IP, DroneProtocol.TCP_PORT), 3000)
                sock.soTimeout = 3000
                val pkt = DroneProtocol.frame(DroneProtocol.cameraCommand(cmd))
                sock.getOutputStream().write(pkt)
                sock.getOutputStream().flush()
                Logger.log("TCP", "$name enviado")
            } catch (e: Exception) {
                Logger.log("TCP", "$name err: $e")
            } finally {
                try {
                    sock?.close()
                } catch (_: Exception) {
                }
                cameraBusy = false
            }
        }, "tcp-$cmd").apply {
            isDaemon = true
            start()
        }
    }

    @Volatile private var cameraBusy = false

    // RTH: replica o FlySendRunnable original no protocolo 4:
    //   FlySendInfo.GoHome=1 -> nativeGetFlySendDataA9(info, length=13, true)
    //   -> 17 bytes em info.dataA9 -> HyFollowHeader (HandFollowPkt, 19 bytes)
    //   + dataA9 -> UDP 19798, repetido a cada ~10 ms por ~1,5 s.
    // No original o GoHome fica ativo por ~1 s e depois e zerado.
    fun sendRTH() {
        if (!isOpen) {
            onStatus?.invoke("Toque Conectar antes de acionar RTH")
            return
        }
        synchronized(rthLock) {
            if (rthActive) {
                Logger.log("RTH", "RTH ja em andamento")
                return
            }
            rthActive = true
        }
        Thread({
            try {
                val info = FlySendInfo()
                info.GoHome = 1
                // VisionType=0 (padrao original) -> HandFollowPkt; nunca e
                // alterado para 3 no app original em voo normal.
                info.VisionType = 0
                SDLActivity.getFlySendDataA9(info, true)
                val dataA9 = info.dataA9
                val packet = if (info.VisionType == 3) {
                    DroneProtocol.frame(dataA9, 0, false)
                } else {
                    val followType = if (info.VisionType == 2) 2 else 3
                    DroneProtocol.followPacket(dataA9, followType, info.SX, info.SY, info.EX, info.EY)
                }
                Logger.log("RTH", "GoHome=${info.GoHome} dataA9=${Logger.hexString(dataA9)}")
                if (dataA9.size < 7 || (dataA9[6].toInt() and 0x20) == 0) {
                    Logger.log("RTH", "AVISO: bit GoHome (byte 6 bit 5) nao esta setado em dataA9")
                }
                Logger.log("RTH", "pacote ${packet.size} bytes: ${Logger.hexString(packet)}")
                onStatus?.invoke("Enviando RTH...")
                val start = System.currentTimeMillis()
                var count = 0
                while (isOpen && System.currentTimeMillis() - start < RTH_DURATION_MS) {
                    sendRaw(packet)
                    count++
                    Thread.sleep(RTH_INTERVAL_MS)
                }
                val elapsed = System.currentTimeMillis() - start
                Logger.log("RTH", "RTH enviado $count vezes em $elapsed ms")
                if (isOpen) onStatus?.invoke("RTH enviado ($count pacotes)")
            } catch (e: Throwable) {
                Logger.log("RTH", "err: $e")
                onStatus?.invoke("RTH falhou: ${e.message}")
            } finally {
                synchronized(rthLock) {
                    rthActive = false
                    rthThread = null
                }
            }
        }, "rth-send").apply {
            isDaemon = true
            synchronized(rthLock) { rthThread = this }
            start()
        }
    }

    fun sendPhoto() = sendCameraCommand(DroneProtocol.CMD_IMG_RC_CAPTURE, "foto")
    fun startVideo() = sendCameraCommand(DroneProtocol.CMD_VID_RC_START, "video inicio")
    fun stopVideo() = sendCameraCommand(DroneProtocol.CMD_VID_RC_STOP, "video parada")

    companion object {
        private const val RTH_DURATION_MS = 1500L
        private const val RTH_INTERVAL_MS = 10L
    }
}
