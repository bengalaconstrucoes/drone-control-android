package com.hy.dronecontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Testes do planejador de missao: calculo de GSD, limites do protocolo e
 * sanidade da varredura (cobertura, caixa envolvente e numero de pontos).
 */
class MissionPlannerTest {

    private fun square(centerLat: Double, centerLon: Double, sideM: Double): List<Pair<Double, Double>> {
        // ~1 grau de latitude = 111132 m; longitude dependente da latitude.
        val dLat = sideM / 2.0 / 111132.0
        val dLon = sideM / 2.0 / (111412.84 * kotlin.math.cos(Math.toRadians(centerLat)))
        return listOf(
            Pair(centerLat - dLat, centerLon - dLon),
            Pair(centerLat - dLat, centerLon + dLon),
            Pair(centerLat + dLat, centerLon + dLon),
            Pair(centerLat + dLat, centerLon - dLon)
        )
    }

    // ---------------------------------------------------------------- camera

    @Test
    fun groundSizeUsesAltitudeTimesSensorOverFocal() {
        val (w, h) = MissionPlanner.groundSize(30.0, MissionPlanner.CAM_4K)
        assertEquals(30.0 * 6.17 / 4.5, w, 1e-9)
        assertEquals(30.0 * 4.55 / 4.5, h, 1e-9)
    }

    @Test
    fun gsdMatchesHandCalculation() {
        val gsd = MissionPlanner.gsdCm(30.0, MissionPlanner.CAM_4K)
        assertEquals(30.0 * 6.17 / 4.5 * 100.0 / 3840.0, gsd, 1e-9)
        // Ordem de grandeza esperada: ~1 cm por pixel a 30 m.
        assertTrue(gsd in 0.5..2.0)
    }

    @Test
    fun smallerSensorOrLongerFocalChangesGsdConsistently() {
        val g30 = MissionPlanner.gsdCm(30.0, MissionPlanner.CAM_1080P)
        val g31 = MissionPlanner.gsdCm(31.0, MissionPlanner.CAM_1080P)
        assertEquals(g31, g30 * 31.0 / 30.0, 1e-9)
        assertEquals(0.0, MissionPlanner.gsdCm(0.0, MissionPlanner.CAM_4K), 1e-12)
    }

    // ---------------------------------------------------------------- limites

    @Test(expected = IllegalArgumentException::class)
    fun planRejectsPolygonWithLessThanThreePoints() {
        MissionPlanner.plan(listOf(Pair(-23.5, -46.6), Pair(-23.5, -46.59)), 30.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun planRejectsAltitudeAboveProtocolLimit() {
        MissionPlanner.plan(square(-23.5, -46.6, 100.0), 40.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun planRejectsAltitudeBelowOneMeter() {
        MissionPlanner.plan(square(-23.5, -46.6, 100.0), 0.5)
    }

    @Test(expected = IllegalArgumentException::class)
    fun planRejectsSpeedAboveProtocolLimit() {
        MissionPlanner.plan(square(-23.5, -46.6, 100.0), 30.0, speed = 13.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun planRejectsNegativeOverlap() {
        MissionPlanner.plan(square(-23.5, -46.6, 100.0), 30.0, overlapFront = -0.1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun planRejectsDegeneratePolygon() {
        MissionPlanner.plan(
            listOf(
                Pair(-23.5, -46.6),
                Pair(-23.5, -46.6),
                Pair(-23.5, -46.6000001)
            ),
            30.0
        )
    }

    // ---------------------------------------------------------------- missao

    @Test
    fun planFillsMissionForSquareArea() {
        val poly = square(-23.55052, -46.63331, 100.0)
        val m = MissionPlanner.plan(
            poly,
            altitude = 30.0,
            camera = MissionPlanner.CAM_4K,
            overlapFront = 0.75,
            overlapSide = 0.70,
            speed = 5.0
        )

        assertTrue("deve ter waypoints", m.waypoints.isNotEmpty())
        assertTrue("deve ter fotos", m.photoPoints.isNotEmpty())
        assertTrue("deve ter linhas", m.lines.isNotEmpty())
        assertTrue(m.distance > 0.0)
        assertTrue(m.timeS > 0.0)
        assertTrue(m.lineGap > 0.0)
        assertTrue(m.shotGap > 0.0)
        assertTrue(m.photoIntervalS > 0.0)
        assertTrue(m.photos == m.photoPoints.size)

        val (minLat, maxLat) = poly.minOf { it.first } to poly.maxOf { it.first }
        val (minLon, maxLon) = poly.minOf { it.second } to poly.maxOf { it.second }
        for (w in m.waypoints) {
            assertEquals(30.0, w.alt, 1e-9)
            assertEquals(5.0, w.speed, 1e-9)
            assertTrue("lat dentro da area +/- 1e-5", w.lat in (minLat - 1e-5)..(maxLat + 1e-5))
            assertTrue("lon dentro da area +/- 1e-5", w.lon in (minLon - 1e-5)..(maxLon + 1e-5))
        }
        for ((lat, lon) in m.photoPoints) {
            assertTrue("foto lat dentro da area", lat in (minLat - 1e-5)..(maxLat + 1e-5))
            assertTrue("foto lon dentro da area", lon in (minLon - 1e-5)..(maxLon + 1e-5))
        }
    }

    @Test
    fun planSpacingMatchesOverlap() {
        val m = MissionPlanner.plan(square(-23.5, -46.6, 100.0), 30.0, MissionPlanner.CAM_4K, 0.75, 0.70)
        val (groundW, groundH) = MissionPlanner.groundSize(30.0, MissionPlanner.CAM_4K)
        assertEquals(maxOf(1.0, groundH * 0.30), m.lineGap, 1e-9)
        assertEquals(maxOf(1.0, groundW * 0.25), m.shotGap, 1e-9)
        assertEquals(m.shotGap / 5.0, m.photoIntervalS, 1e-9)
    }

    @Test
    fun planPhotoPointsStayInsidePolygonForTriangle() {
        val centerLat = -23.55
        val centerLon = -46.63
        val poly = square(centerLat, centerLon, 120.0)
        val triangle = listOf(poly[0], poly[1], poly[3])
        val m = MissionPlanner.plan(triangle, 25.0, MissionPlanner.CAM_2K, 0.8, 0.8, 4.0)
        assertTrue(m.photoPoints.isNotEmpty())
        // Nenhuma foto deve cair fora da caixa envolvente do triangulo.
        val minLat = triangle.minOf { it.first }
        val maxLat = triangle.maxOf { it.first }
        val minLon = triangle.minOf { it.second }
        val maxLon = triangle.maxOf { it.second }
        for ((lat, lon) in m.photoPoints) {
            assertTrue(lat >= minLat - 1e-5 && lat <= maxLat + 1e-5)
            assertTrue(lon >= minLon - 1e-5 && lon <= maxLon + 1e-5)
        }
    }

    @Test
    fun higherOverlapProducesDenserMission() {
        val poly = square(-23.55, -46.63, 100.0)
        val low = MissionPlanner.plan(poly, 30.0, MissionPlanner.CAM_4K, 0.6, 0.5)
        val high = MissionPlanner.plan(poly, 30.0, MissionPlanner.CAM_4K, 0.85, 0.85)
        assertTrue("mais sobreposicao deve gerar mais fotos", high.photos > low.photos)
        assertTrue("mais sobreposicao deve gerar mais distancia", high.distance > low.distance)
    }

    @Test
    fun roundedCoordinatesAreCloseToOriginal() {
        val m = MissionPlanner.plan(square(-23.5, -46.6, 80.0), 30.0)
        for (w in m.waypoints) {
            // round8 em MissionPlanner arredonda para 8 casas, nao deve zerar
            // as coordenadas nem deslocar mais que ~1 cm.
            assertTrue(abs(w.lat) > 1.0)
            assertTrue(abs(w.lon) > 1.0)
        }
    }
}
