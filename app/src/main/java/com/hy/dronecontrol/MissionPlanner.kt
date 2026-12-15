package com.hy.dronecontrol

// Porta simplificada de mission.py: varredura boustrophedon.
object MissionPlanner {
    data class Camera(val w: Int, val h: Int, val sensorW: Double, val sensorH: Double, val focal: Double)
    val CAM_1080P = Camera(2048, 1080, 6.17, 4.55, 4.5)

    fun groundSize(alt: Double, cam: Camera): Pair<Double, Double> {
        val w = alt * cam.sensorW / cam.focal
        val h = alt * cam.sensorH / cam.focal
        return Pair(w, h)
    }

    // Converte poligono (lat,lon) em lista de waypoints (lat,lon).
    fun plan(polygon: List<Pair<Double, Double>>, alt: Double, cam: Camera,
            front: Double, side: Double, speed: Double): List<Pair<Double, Double>> {
        if (polygon.size < 3) return emptyList()
        val (gw, gh) = groundSize(alt, cam)
        val shotGap = gw * (1 - front)
        val lineGap = gh * (1 - side)
        // Bounding box
        val minLat = polygon.minOf { it.first }
        val maxLat = polygon.maxOf { it.first }
        val minLon = polygon.minOf { it.second }
        val maxLon = polygon.maxOf { it.second }
        val cosLat = Math.cos(Math.toRadians((minLat + maxLat) / 2))
        val mPerDegLat = 111320.0
        val mPerDegLon = 111320.0 * cosLat
        val widthM = (maxLon - minLon) * mPerDegLon
        val heightM = (maxLat - minLat) * mPerDegLat
        // linhas horizontais (por latitude)
        val pts = mutableListOf<Pair<Double, Double>>()
        var y = minLat
        var lineIdx = 0
        while (y <= maxLat) {
            val xStart: Double
            val xEnd: Double
            if (lineIdx % 2 == 0) { xStart = minLon; xEnd = maxLon } else { xStart = maxLon; xEnd = minLon }
            // amostra ao longo da linha
            var x = xStart
            while (if (lineIdx % 2 == 0) x <= xEnd else x >= xEnd) {
                pts.add(Pair(y, x))
                x += if (lineIdx % 2 == 0) shotGap / mPerDegLon else -shotGap / mPerDegLon
            }
            y += lineGap / mPerDegLat
            lineIdx++
        }
        return pts
    }
}
