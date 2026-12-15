package com.hy.dronecontrol

// Porta de mission.py: varredura boustrophedon pelo maior eixo.
object MissionPlanner {
    data class Camera(val w: Int, val h: Int, val sensorW: Double, val sensorH: Double, val focal: Double)
    val CAM_4K = Camera(4096, 2160, 6.17, 4.55, 4.5)
    val CAM_2K = Camera(2048, 1080, 6.17, 4.55, 4.5)
    val CAM_1080P = Camera(2048, 1080, 6.17, 4.55, 4.5)

    fun groundSize(alt: Double, cam: Camera): Pair<Double, Double> {
        val w = alt * cam.sensorW / cam.focal
        val h = alt * cam.sensorH / cam.focal
        return Pair(w, h)
    }

    fun plan(polygon: List<Pair<Double, Double>>, alt: Double, cam: Camera,
            front: Double, side: Double, speed: Double): List<Pair<Double, Double>> {
        if (polygon.size < 3) return emptyList()
        val (gw, gh) = groundSize(alt, cam)
        val shotGap = gw * (1 - front)
        val lineGap = gh * (1 - side)
        val minLat = polygon.minOf { it.first }
        val maxLat = polygon.maxOf { it.first }
        val minLon = polygon.minOf { it.second }
        val maxLon = polygon.maxOf { it.second }
        val cosLat = Math.cos(Math.toRadians((minLat + maxLat) / 2))
        val mPerDegLat = 111320.0
        val mPerDegLon = 111320.0 * cosLat
        val widthM = (maxLon - minLon) * mPerDegLon
        val heightM = (maxLat - minLat) * mPerDegLat
        val pts = mutableListOf<Pair<Double, Double>>()
        // Varre pelo maior eixo
        if (widthM >= heightM) {
            // linhas verticais (por longitude)
            var x = minLon
            var lineIdx = 0
            while (x <= maxLon) {
                val yStart: Double
                val yEnd: Double
                if (lineIdx % 2 == 0) { yStart = minLat; yEnd = maxLat } else { yStart = maxLat; yEnd = minLat }
                var y = yStart
                while (if (lineIdx % 2 == 0) y <= yEnd else y >= yEnd) {
                    pts.add(Pair(y, x))
                    y += if (lineIdx % 2 == 0) shotGap / mPerDegLat else -shotGap / mPerDegLat
                }
                x += lineGap / mPerDegLon
                lineIdx++
            }
        } else {
            // linhas horizontais (por latitude)
            var y = minLat
            var lineIdx = 0
            while (y <= maxLat) {
                val xStart: Double
                val xEnd: Double
                if (lineIdx % 2 == 0) { xStart = minLon; xEnd = maxLon } else { xStart = maxLon; xEnd = minLon }
                var x = xStart
                while (if (lineIdx % 2 == 0) x <= xEnd else x >= xEnd) {
                    pts.add(Pair(y, x))
                    x += if (lineIdx % 2 == 0) shotGap / mPerDegLon else -shotGap / mPerDegLon
                }
                y += lineGap / mPerDegLat
                lineIdx++
            }
        }
        return pts
    }
}
