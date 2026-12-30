package org.lizardapps.sat.core

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Frames, observer geometry, sun and moon. */
object Astro {
    private const val EARTH_A = 6378.137                        // WGS-84
    private const val EARTH_F = 1 / 298.257223563
    private const val EARTH_E2 = EARTH_F * (2 - EARTH_F)
    private const val EARTH_RATE = 7.2921158553e-5              // rad/s, the derivative of gmst
    private const val SUN_RADIUS = 695_700.0
    private const val AU = 149_597_870.7
    private const val DEG = PI / 180
    private val POINTS = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")

    private fun daysSinceJ2000(tMs: Double) = (tMs - 946_728_000_000.0) / 86_400_000.0

    /** Greenwich mean sidereal time (IAU 1982), radians. UT1 is taken as UTC. */
    fun gmst(tMs: Double): Double {
        val t = daysSinceJ2000(tMs) / 36525
        val seconds = 67310.54841 + (876600.0 * 3600 + 8640184.812866) * t + 0.093104 * t * t - 6.2e-6 * t * t * t
        return seconds.mod(86400.0) * PI / 43200
    }

    private fun rotateZ(v: Vec3, angle: Double): Vec3 {
        val c = cos(angle)
        val s = sin(angle)
        return Vec3(c * v.x + s * v.y, c * v.y - s * v.x, v.z)
    }

    fun temeToEcef(s: State, tMs: Double): State {
        val theta = gmst(tMs)
        val r = rotateZ(s.r, theta)
        val v = rotateZ(s.v, theta)
        return State(r, Vec3(v.x + EARTH_RATE * r.y, v.y - EARTH_RATE * r.x, v.z))
    }

    fun toGeodetic(ecef: Vec3): Geodetic {
        val p = hypot(ecef.x, ecef.y)
        var lat = atan2(ecef.z, p * (1 - EARTH_E2))
        repeat(6) {
            val s = sin(lat)
            lat = atan2(ecef.z + EARTH_E2 * EARTH_A / sqrt(1 - EARTH_E2 * s * s) * s, p)
        }
        val s = sin(lat)
        val alt = p * cos(lat) + ecef.z * s - EARTH_A * sqrt(1 - EARTH_E2 * s * s)
        return Geodetic(lat / DEG, atan2(ecef.y, ecef.x) / DEG, alt)
    }

    fun toEcef(g: Geodetic): Vec3 {
        val lat = g.lat * DEG
        val lon = g.lon * DEG
        val n = EARTH_A / sqrt(1 - EARTH_E2 * sin(lat) * sin(lat))
        val p = (n + g.altKm) * cos(lat)
        return Vec3(p * cos(lon), p * sin(lon), (n * (1 - EARTH_E2) + g.altKm) * sin(lat))
    }

    fun look(station: Station, ecef: State): Look {
        val d = ecef.r - toEcef(Geodetic(station.lat, station.lon, station.altM / 1000))
        val lat = station.lat * DEG
        val lon = station.lon * DEG
        val outward = cos(lon) * d.x + sin(lon) * d.y
        val east = cos(lon) * d.y - sin(lon) * d.x
        val north = cos(lat) * d.z - sin(lat) * outward
        val up = cos(lat) * outward + sin(lat) * d.z
        val range = d.length
        return Look((atan2(east, north) / DEG).mod(360.0), atan2(up, hypot(east, north)) / DEG, range, (d dot ecef.v) / range)
    }

    /** From ecliptic coordinates of date (degrees) to equatorial ones. */
    private fun fromEcliptic(lon: Double, lat: Double, distance: Double, days: Double): Vec3 {
        val eps = (23.439291 - 3.56e-7 * days) * DEG
        val x = cos(lat * DEG) * cos(lon * DEG)
        val y = cos(lat * DEG) * sin(lon * DEG)
        val z = sin(lat * DEG)
        return Vec3(x, cos(eps) * y - sin(eps) * z, sin(eps) * y + cos(eps) * z) * distance
    }

    /** Position of the sun in TEME, km. Low precision (0.01 degrees) is enough. */
    fun sun(tMs: Double): Vec3 {
        val n = daysSinceJ2000(tMs)
        val g = (357.528 + 0.9856003 * n) * DEG
        val lon = 280.460 + 0.9856474 * n + 1.915 * sin(g) + 0.020 * sin(2 * g)
        val distance = (1.00014 - 0.01671 * cos(g) - 0.00014 * cos(2 * g)) * AU
        return fromEcliptic(lon, 0.0, distance, n)
    }

    /** Position of the moon in TEME, km. Better than 0.3 degrees. */
    fun moon(tMs: Double): Vec3 {
        // Main terms of the series in Meeus, "Astronomical Algorithms", chapter 47.
        val n = daysSinceJ2000(tMs)
        val t = n / 36525
        val l = 218.3164477 + 481267.88123421 * t
        val d = (297.8501921 + 445267.1114034 * t) * DEG
        val m = (357.5291092 + 35999.0502909 * t) * DEG
        val a = (134.9633964 + 477198.8675055 * t) * DEG      // mean anomaly of the moon
        val f = (93.2720950 + 483202.0175233 * t) * DEG
        val lon = l + 6.288774 * sin(a) + 1.274027 * sin(2 * d - a) + 0.658314 * sin(2 * d) + 0.213618 * sin(2 * a) - 0.185116 * sin(m) -
            0.114332 * sin(2 * f) + 0.058793 * sin(2 * d - 2 * a) + 0.057066 * sin(2 * d - m - a) + 0.053322 * sin(2 * d + a) +
            0.045758 * sin(2 * d - m) - 0.040923 * sin(m - a) - 0.034720 * sin(d) - 0.030383 * sin(m + a)
        val lat = 5.128122 * sin(f) + 0.280602 * sin(a + f) + 0.277693 * sin(a - f) + 0.173237 * sin(2 * d - f) +
            0.055413 * sin(2 * d - a + f) + 0.046271 * sin(2 * d - a - f) + 0.032573 * sin(2 * d + f) + 0.017198 * sin(2 * a + f)
        val distance = 385000.56 - 20905.355 * cos(a) - 3699.111 * cos(2 * d - a) - 2955.968 * cos(2 * d) - 569.925 * cos(2 * a) +
            48.888 * cos(m) - 204.586 * cos(2 * d - m) - 170.733 * cos(2 * d + a) - 152.138 * cos(2 * d - m - a) -
            129.620 * cos(m - a) + 108.743 * cos(d) + 104.755 * cos(m + a)
        return fromEcliptic(lon, lat, distance, n)
    }

    /** Azimuth and elevation of a TEME position with no velocity (sun, moon), with the parallax. */
    fun lookAtBody(station: Station, teme: Vec3, tMs: Double): Look =
        look(station, State(rotateZ(teme, gmst(tMs)), Vec3(0.0, 0.0, 0.0))).copy(rangeRate = 0.0)

    /** False inside the umbra or more than half of the penumbra. */
    fun sunlit(satTeme: Vec3, tMs: Double): Boolean {
        // Half of the sun is covered when its centre is on the limb of the Earth.
        val toSun = sun(tMs) - satTeme
        val r = satTeme.length
        val fromNadir = acos((-(satTeme dot toSun) / (r * toSun.length)).coerceIn(-1.0, 1.0))
        return fromNadir >= asin((EARTH_A / r).coerceAtMost(1.0))
    }

    /** Radius of the footprint on the ground, km, for an elevation of [minEl] degrees. */
    fun footprintRadiusKm(altKm: Double, minEl: Double = 0.0): Double {
        val el = minEl * DEG
        val angle = acos((EARTH_A * cos(el) / (EARTH_A + altKm)).coerceIn(-1.0, 1.0)) - el
        return EARTH_A * angle.coerceAtLeast(0.0)
    }

    /** Maidenhead locator, 6 characters, and back (centre of the square; 4, 6 or 8 characters; null if it is not valid). */
    fun toLocator(lat: Double, lon: Double): String {
        // In units of the subsquare: 5' of longitude, 2.5' of latitude.
        val x = floor((lon + 180).mod(360.0) * 12).toInt().coerceIn(0, 4319)
        val y = floor((lat + 90) * 24).toInt().coerceIn(0, 4319)
        return "${'A' + x / 240}${'A' + y / 240}${x / 24 % 10}${y / 24 % 10}${'a' + x % 24}${'a' + y % 24}"
    }

    fun fromLocator(text: String): Pair<Double, Double>? {
        val s = text.trim().uppercase()
        if (s.length !in listOf(4, 6, 8)) return null
        val bases = listOf('A' to 18, '0' to 10, 'A' to 24, '0' to 10)
        var lon = -180.0
        var lat = -90.0
        var width = 360.0
        var height = 180.0
        for (pair in 0 until s.length / 2) {
            val (first, count) = bases[pair]
            val x = s[2 * pair] - first
            val y = s[2 * pair + 1] - first
            if (x !in 0 until count || y !in 0 until count) return null
            width /= count
            height /= count
            lon += x * width
            lat += y * height
        }
        return lat + height / 2 to lon + width / 2
    }

    /** Compass name in 16 points: N, NNE, NE... */
    fun compass(az: Double): String = POINTS[floor(az.mod(360.0) / 22.5 + 0.5).toInt() % 16]
}
