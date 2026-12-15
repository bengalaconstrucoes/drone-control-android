package com.hy.dronecontrol

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.atan2

// Porta de mission.py (app PC): projeta o poligono em metros, gira pela
// maior aresta e varre o contorno com linhas paralelas (scanline).
object MissionPlanner {
    data class Camera(
        val name: String,
        val imageW: Int,
        val imageH: Int,
        val sensorW: Double,
        val sensorH: Double,
        val focal: Double
    )

    val CAM_4K = Camera("4K", 3840, 2160, 6.17, 4.55, 4.5)
    val CAM_2K = Camera("2K", 2560, 1440, 6.17, 4.55, 4.5)
    val CAM_1080P = Camera("1080p", 2048, 1080, 6.17, 4.55, 4.5)

    data class Waypoint(
        val lat: Double,
        val lon: Double,
        val alt: Double,
        val speed: Double,
        val photo: Boolean = true
    )

    data class Line(val lat1: Double, val lon1: Double, val lat2: Double, val lon2: Double)

    data class Mission(
        val waypoints: List<Waypoint>,
        val photoPoints: List<Pair<Double, Double>>,
        val lines: List<Line>,
        val photos: Int,
        val distance: Double,
        val timeS: Double,
        val gsdCm: Double,
        val lineGap: Double,
        val shotGap: Double,
        val photoIntervalS: Double
    )

    fun groundSize(altitude: Double, cam: Camera): Pair<Double, Double> {
        val w = altitude * cam.sensorW / cam.focal
        val h = altitude * cam.sensorH / cam.focal
        return Pair(w, h)
    }

    fun gsdCm(altitude: Double, cam: Camera): Double {
        val w = groundSize(altitude, cam).first
        return w * 100.0 / cam.imageW
    }

    private fun metersPerDeg(lat: Double): Pair<Double, Double> {
        val my = 111132.92 - 559.82 * cos(2.0 * Math.toRadians(lat))
        val mx = 111412.84 * cos(Math.toRadians(lat))
        return Pair(if (kotlin.math.abs(my) < 1e-9) 1e-9 else my, if (kotlin.math.abs(mx) < 1e-9) 1e-9 else mx)
    }

    private fun rotate(points: List<Pair<Double, Double>>, angle: Double): List<Pair<Double, Double>> {
        val c = cos(angle)
        val s = sin(angle)
        return points.map { Pair(it.first * c - it.second * s, it.first * s + it.second * c) }
    }

    private fun longestEdgeBearing(polygon: List<Pair<Double, Double>>): Double {
        var bestLen = 0.0
        var best = 0.0
        val n = polygon.size
        for (i in 0 until n) {
            val (lat1, lon1) = polygon[i]
            val (lat2, lon2) = polygon[(i + 1) % n]
            val (my, mx) = metersPerDeg(lat1)
            val dx = (lon2 - lon1) * mx
            val dy = (lat2 - lat1) * my
            val len = hypot(dx, dy)
            if (len > bestLen) {
                bestLen = len
                best = atan2(dy, dx)
            }
        }
        return best
    }

    private fun scanline(rotated: List<Pair<Double, Double>>, y: Double): List<Pair<Double, Double>> {
        val xs = mutableListOf<Double>()
        val n = rotated.size
        for (i in 0 until n) {
            val (x1, y1) = rotated[i]
            val (x2, y2) = rotated[(i + 1) % n]
            if ((y1 > y) != (y2 > y)) {
                xs.add(x1 + (y - y1) * (x2 - x1) / (y2 - y1))
            }
        }
        xs.sort()
        val out = mutableListOf<Pair<Double, Double>>()
        var i = 0
        while (i + 1 < xs.size) {
            out.add(Pair(xs[i], xs[i + 1]))
            i += 2
        }
        return out
    }

    private fun round8(v: Double): Double = (v * 1e8).roundToLong() / 1e8

    fun plan(
        polygon: List<Pair<Double, Double>>,
        altitude: Double,
        camera: Camera = CAM_4K,
        overlapFront: Double = 0.75,
        overlapSide: Double = 0.70,
        speed: Double = 5.0,
        hover: Int = 0
    ): Mission {
        require(polygon.size >= 3) { "o contorno precisa de pelo menos 3 pontos" }
        // Limites do protocolo: altitude em 5 bits (1..31 m) e velocidade em 7 bits (0,1..12,0 m/s por seguranca).
        require(altitude in 1.0..31.0) { "altitude fora da faixa do protocolo (1 a 31 m)" }
        require(speed in 0.1..DroneProtocol.MAX_WAYPOINT_SPEED) { "velocidade fora da faixa do protocolo (0,1 a ${DroneProtocol.MAX_WAYPOINT_SPEED} m/s)" }
        require(overlapFront in 0.0..0.95) { "sobreposicao frontal fora da faixa (0 a 95%)" }
        require(overlapSide in 0.0..0.95) { "sobreposicao lateral fora da faixa (0 a 95%)" }

        val lat0 = polygon.sumOf { it.first } / polygon.size
        val lon0 = polygon.sumOf { it.second } / polygon.size
        val (my, mx) = metersPerDeg(lat0)
        val flat = polygon.map { Pair((it.second - lon0) * mx, (it.first - lat0) * my) }
        require(flat.any { hypot(it.first, it.second) > 0.5 }) { "contorno degenerado (pontos coincidentes)" }

        val bearing = longestEdgeBearing(polygon)
        val rotated = rotate(flat, -bearing)

        val (groundW, groundH) = groundSize(altitude, camera)
        val gap = max(1.0, groundH * (1.0 - overlapSide))
        val shot = max(1.0, groundW * (1.0 - overlapFront))

        val ys = rotated.map { it.second }
        var y = (ys.minOrNull() ?: 0.0) + gap / 2.0
        val ymax = ys.maxOrNull() ?: y

        val lines = mutableListOf<Pair<Pair<Double, Double>, Pair<Double, Double>>>()
        val waypoints = mutableListOf<Pair<Double, Double>>()
        var distance = 0.0
        var flip = false
        while (y < ymax) {
            for ((x1, x2) in scanline(rotated, y)) {
                if (x2 - x1 < 1.0) continue
                var a = Pair(x1, y)
                var b = Pair(x2, y)
                if (flip) {
                    a = Pair(x2, y)
                    b = Pair(x1, y)
                }
                lines.add(Pair(a, b))
                flip = !flip
                val length = hypot(b.first - a.first, b.second - a.second)
                distance += length
                val steps = max(1, min(10000, floor(length / shot).toInt()))
                for (i in 0..steps) {
                    val t = i.toDouble() / steps
                    waypoints.add(Pair(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t))
                }
                if (length - steps * shot > shot * 0.3) waypoints.add(b)
            }
            y += gap
        }
        require(waypoints.isNotEmpty()) { "a area e menor que uma faixa de voo" }

        fun unproject(p: Pair<Double, Double>): Pair<Double, Double> {
            val r = rotate(listOf(p), bearing)[0]
            return Pair(lat0 + r.second / my, lon0 + r.first / mx)
        }

        val outLines = lines.map { (a, b) ->
            val la = unproject(a)
            val lb = unproject(b)
            Line(la.first, la.second, lb.first, lb.second)
        }
        // Pontos de foto: grade completa (um por foto).
        val photoPts = waypoints.map { p ->
            val ll = unproject(p)
            Pair(round8(ll.first), round8(ll.second))
        }.distinct()
        // Waypoints de navegacao: apenas as quinas (extremos das linhas),
        // para economizar os 31 pontos do protocolo.
        val navPts = mutableListOf<Pair<Double, Double>>()
        for (l in outLines) {
            val s = Pair(l.lat1, l.lon1)
            val e = Pair(l.lat2, l.lon2)
            if (navPts.isEmpty() || navPts.last() != s) navPts.add(s)
            if (navPts.last() != e) navPts.add(e)
        }
        require(navPts.isNotEmpty()) { "a area e menor que uma faixa de voo" }
        val outNav = navPts.map { (la, lo) ->
            Waypoint(la, lo, altitude, speed, true)
        }
        val timeS = distance / max(0.5, speed) + photoPts.size * 0.4

        return Mission(
            waypoints = outNav,
            photoPoints = photoPts,
            lines = outLines,
            photos = photoPts.size,
            distance = distance,
            timeS = timeS,
            gsdCm = gsdCm(altitude, camera),
            lineGap = gap,
            shotGap = shot,
            photoIntervalS = shot / max(0.5, speed)
        )
    }
}
