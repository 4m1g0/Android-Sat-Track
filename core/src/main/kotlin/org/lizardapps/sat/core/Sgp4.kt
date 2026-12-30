package org.lizardapps.sat.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * SGP4 and SDP4 (deep space), after Vallado et al., "Revisiting Spacetrack Report #3", with WGS-72 constants and improved mode.
 * Port of Vallado's sgp4unit as found in sgp4/propagation.py of the Python package `sgp4` by Brandon Rhodes (MIT licence). The variable
 * names are those of the original.
 */
class Sgp4(val elements: Elements) : Propagator {
    // Mean elements in radians and radians a minute.
    private val ecco = elements.eccentricity
    private val inclo = elements.inclination * DEG
    private val nodeo = elements.raan * DEG
    private val argpo = elements.argPerigee * DEG
    private val mo = elements.meanAnomaly * DEG
    private val bstar = elements.bstar
    private val valid = ecco >= 0.0 && ecco < 1.0 && elements.meanMotion > 0.0 &&
        (inclo + nodeo + argpo + mo + bstar + elements.meanMotion + elements.epochMs).isFinite()

    private val no: Double              // un-Kozai'd mean motion
    private val simple: Boolean
    private val mdot: Double
    private val argpdot: Double
    private val nodedot: Double
    private val nodecf: Double
    private val cc1: Double
    private val cc4: Double
    private val cc5: Double
    private val t2cof: Double
    private val omgcof: Double
    private val xmcof: Double
    private val eta: Double
    private val delmo: Double
    private val sinmao: Double
    private val aycof: Double
    private val xlcof: Double
    private val con41: Double
    private val x1mth2: Double
    private val x7thm1: Double
    private var d2 = 0.0
    private var d3 = 0.0
    private var d4 = 0.0
    private var t3cof = 0.0
    private var t4cof = 0.0
    private var t5cof = 0.0
    private val deep: DeepSpace?

    init {
        val eccsq = ecco * ecco
        val omeosq = 1.0 - eccsq
        val rteosq = sqrt(omeosq)
        val cosio = cos(inclo)
        val cosio2 = cosio * cosio
        val sinio = sin(inclo)

        val noKozai = elements.meanMotion / (1440.0 / TWOPI)
        val ak = (XKE / noKozai).pow(X2O3)
        val d1 = 0.75 * J2 * (3.0 * cosio2 - 1.0) / (rteosq * omeosq)
        var del = d1 / (ak * ak)
        val adel = ak * (1.0 - del * del - del * (1.0 / 3.0 + 134.0 * del * del / 81.0))
        del = d1 / (adel * adel)
        no = noKozai / (1.0 + del)

        val ao = (XKE / no).pow(X2O3)
        val po = ao * omeosq
        val con42 = 1.0 - 5.0 * cosio2
        con41 = -con42 - cosio2 - cosio2
        val posq = po * po
        val rp = ao * (1.0 - ecco)
        // Days since 1949 December 31 00:00 UT, the time base of the model.
        val epoch = elements.epochMs / 86_400_000.0 + 7306.0
        val gsto = gstime(epoch + 2433281.5)

        var sfour = 78.0 / RE + 1.0
        var qzms24 = ((120.0 - 78.0) / RE).pow(4)
        val perige = (rp - 1.0) * RE
        if (perige < 156.0) {
            val s = if (perige < 98.0) 20.0 else perige - 78.0
            qzms24 = ((120.0 - s) / RE).pow(4)
            sfour = s / RE + 1.0
        }
        val pinvsq = 1.0 / posq
        val tsi = 1.0 / (ao - sfour)
        eta = ao * ecco * tsi
        val etasq = eta * eta
        val eeta = ecco * eta
        val psisq = abs(1.0 - etasq)
        val coef = qzms24 * tsi.pow(4.0)
        val coef1 = coef / psisq.pow(3.5)
        val cc2 = coef1 * no * (ao * (1.0 + 1.5 * etasq + eeta * (4.0 + etasq)) +
            0.375 * J2 * tsi / psisq * con41 * (8.0 + 3.0 * etasq * (8.0 + etasq)))
        cc1 = bstar * cc2
        val cc3 = if (ecco > 1.0e-4) -2.0 * coef * tsi * J3OJ2 * no * sinio / ecco else 0.0
        x1mth2 = 1.0 - cosio2
        cc4 = 2.0 * no * coef1 * ao * omeosq * (eta * (2.0 + 0.5 * etasq) + ecco * (0.5 + 2.0 * etasq) - J2 * tsi / (ao * psisq) *
            (-3.0 * con41 * (1.0 - 2.0 * eeta + etasq * (1.5 - 0.5 * eeta)) +
            0.75 * x1mth2 * (2.0 * etasq - eeta * (1.0 + etasq)) * cos(2.0 * argpo)))
        cc5 = 2.0 * coef1 * ao * omeosq * (1.0 + 2.75 * (etasq + eeta) + eeta * etasq)
        val cosio4 = cosio2 * cosio2
        val temp1 = 1.5 * J2 * pinvsq * no
        val temp2 = 0.5 * temp1 * J2 * pinvsq
        val temp3 = -0.46875 * J4 * pinvsq * pinvsq * no
        mdot = no + 0.5 * temp1 * rteosq * con41 + 0.0625 * temp2 * rteosq * (13.0 - 78.0 * cosio2 + 137.0 * cosio4)
        argpdot = -0.5 * temp1 * con42 + 0.0625 * temp2 * (7.0 - 114.0 * cosio2 + 395.0 * cosio4) + temp3 * (3.0 - 36.0 * cosio2 + 49.0 * cosio4)
        val xhdot1 = -temp1 * cosio
        nodedot = xhdot1 + (0.5 * temp2 * (4.0 - 19.0 * cosio2) + 2.0 * temp3 * (3.0 - 7.0 * cosio2)) * cosio
        omgcof = bstar * cc3 * cos(argpo)
        xmcof = if (ecco > 1.0e-4) -X2O3 * coef * bstar / eeta else 0.0
        nodecf = 3.5 * omeosq * xhdot1 * cc1
        t2cof = 1.5 * cc1
        xlcof = xlcof(sinio, cosio)
        aycof = -0.5 * J3OJ2 * sinio
        val delmotemp = 1.0 + eta * cos(mo)
        delmo = delmotemp * delmotemp * delmotemp
        sinmao = sin(mo)
        x7thm1 = 7.0 * cosio2 - 1.0

        val isDeep = TWOPI / no >= 225.0
        deep = if (isDeep) DeepSpace(epoch, gsto) else null
        simple = isDeep || rp < 220.0 / RE + 1.0
        if (!simple) {
            val cc1sq = cc1 * cc1
            d2 = 4.0 * ao * tsi * cc1sq
            val temp = d2 * tsi * cc1 / 3.0
            d3 = (17.0 * ao + sfour) * temp
            d4 = 0.5 * temp * ao * tsi * (221.0 * ao + 31.0 * sfour) * cc1
            t3cof = d2 + 2.0 * cc1sq
            t4cof = 0.25 * (3.0 * d3 + cc1 * (12.0 * d2 + 10.0 * cc1sq))
            t5cof = 0.2 * (3.0 * d4 + 12.0 * cc1 * d3 + 6.0 * d2 * d2 + 15.0 * cc1sq * (2.0 * d2 + cc1sq))
        }
    }

    override fun propagate(tMs: Double): State? {
        val t = (tMs - elements.epochMs) / 60_000.0
        // The bound also stops the deep space integrator from running away on absurd times.
        if (!valid || !(abs(t) <= MAX_MINUTES)) return null

        // Secular gravity and atmospheric drag.
        val xmdf = mo + mdot * t
        val argpdf = argpo + argpdot * t
        var argpm = argpdf
        var mm = xmdf
        val t2 = t * t
        var nodem = nodeo + nodedot * t + nodecf * t2
        var tempa = 1.0 - cc1 * t
        var tempe = bstar * cc4 * t
        var templ = t2cof * t2
        if (!simple) {
            val delmtemp = 1.0 + eta * cos(xmdf)
            val temp = omgcof * t + xmcof * (delmtemp * delmtemp * delmtemp - delmo)
            mm = xmdf + temp
            argpm = argpdf - temp
            val t3 = t2 * t
            val t4 = t3 * t
            tempa = tempa - d2 * t2 - d3 * t3 - d4 * t4
            tempe += bstar * cc5 * (sin(mm) - sinmao)
            templ = templ + t3cof * t3 + t4 * (t4cof + t * t5cof)
        }

        var nm = no
        var em = ecco
        var inclm = inclo
        val mean = if (deep == null) null else Mean(em, inclm, nodem, argpm, mm, nm).also { deep.secular(t, it) }
        if (mean != null) {
            em = mean.e
            inclm = mean.i
            nodem = mean.node
            argpm = mean.argp
            mm = mean.m
            nm = mean.n
        }

        if (nm <= 0.0) return null
        val am = (XKE / nm).pow(X2O3) * tempa * tempa
        nm = XKE / am.pow(1.5)
        em -= tempe
        if (em >= 1.0 || em < -0.001) return null
        if (em < 1.0e-6) em = 1.0e-6
        mm += no * templ
        var xlm = mm + argpm + nodem
        nodem %= TWOPI
        argpm %= TWOPI
        xlm %= TWOPI
        mm = (xlm - argpm - nodem) % TWOPI

        // Lunar and solar periodics.
        var ep = em
        var xincp = inclm
        var argpp = argpm
        var nodep = nodem
        var mp = mm
        var sinip = sin(xincp)
        var cosip = cos(xincp)
        var aycof = aycof
        var xlcof = xlcof
        var con41 = con41
        var x1mth2 = x1mth2
        var x7thm1 = x7thm1
        if (mean != null) {
            mean.e = ep
            mean.i = xincp
            mean.node = nodep
            mean.argp = argpp
            mean.m = mp
            deep!!.periodics(t, mean)
            ep = mean.e
            xincp = mean.i
            nodep = mean.node
            argpp = mean.argp
            mp = mean.m
            if (xincp < 0.0) {
                xincp = -xincp
                nodep += PI
                argpp -= PI
            }
            if (ep < 0.0 || ep > 1.0) return null
            sinip = sin(xincp)
            cosip = cos(xincp)
            aycof = -0.5 * J3OJ2 * sinip
            xlcof = xlcof(sinip, cosip)
            val cosisq = cosip * cosip
            con41 = 3.0 * cosisq - 1.0
            x1mth2 = 1.0 - cosisq
            x7thm1 = 7.0 * cosisq - 1.0
        }

        // Long period periodics.
        val axnl = ep * cos(argpp)
        var temp = 1.0 / (am * (1.0 - ep * ep))
        val aynl = ep * sin(argpp) + temp * aycof
        val xl = mp + argpp + nodep + temp * xlcof * axnl

        // Kepler's equation.
        val u = (xl - nodep) % TWOPI
        var eo1 = u
        var tem5 = 9999.9
        var ktr = 1
        var sineo1 = 0.0
        var coseo1 = 0.0
        while (abs(tem5) >= 1.0e-12 && ktr <= 10) {
            sineo1 = sin(eo1)
            coseo1 = cos(eo1)
            tem5 = 1.0 - coseo1 * axnl - sineo1 * aynl
            tem5 = (u - aynl * coseo1 + axnl * sineo1 - eo1) / tem5
            tem5 = tem5.coerceIn(-0.95, 0.95)
            eo1 += tem5
            ktr++
        }

        // Short period periodics.
        val ecose = axnl * coseo1 + aynl * sineo1
        val esine = axnl * sineo1 - aynl * coseo1
        val el2 = axnl * axnl + aynl * aynl
        val pl = am * (1.0 - el2)
        if (pl < 0.0) return null
        val rl = am * (1.0 - ecose)
        val rdotl = sqrt(am) * esine / rl
        val rvdotl = sqrt(pl) / rl
        val betal = sqrt(1.0 - el2)
        temp = esine / (1.0 + betal)
        val sinu = am / rl * (sineo1 - aynl - axnl * temp)
        val cosu = am / rl * (coseo1 - axnl + aynl * temp)
        var su = atan2(sinu, cosu)
        val sin2u = (cosu + cosu) * sinu
        val cos2u = 1.0 - 2.0 * sinu * sinu
        temp = 1.0 / pl
        val temp1 = 0.5 * J2 * temp
        val temp2 = temp1 * temp
        val mrt = rl * (1.0 - 1.5 * temp2 * betal * con41) + 0.5 * temp1 * x1mth2 * cos2u
        // Below one Earth radius the satellite has decayed. Written this way to reject NaN too.
        if (!(mrt >= 1.0)) return null
        su -= 0.25 * temp2 * x7thm1 * sin2u
        val xnode = nodep + 1.5 * temp2 * cosip * sin2u
        val xinc = xincp + 1.5 * temp2 * cosip * sinip * cos2u
        val mvt = rdotl - nm * temp1 * x1mth2 * sin2u / XKE
        val rvdot = rvdotl + nm * temp1 * (x1mth2 * cos2u + 1.5 * con41) / XKE

        // Orientation vectors.
        val sinsu = sin(su)
        val cossu = cos(su)
        val snod = sin(xnode)
        val cnod = cos(xnode)
        val sini = sin(xinc)
        val cosi = cos(xinc)
        val xmx = -snod * cosi
        val xmy = cnod * cosi
        val ux = xmx * sinsu + cnod * cossu
        val uy = xmy * sinsu + snod * cossu
        val uz = sini * sinsu
        val vx = xmx * cossu - cnod * sinsu
        val vy = xmy * cossu - snod * sinsu
        val vz = sini * cossu
        val mr = mrt * RE
        val vkmpersec = RE * XKE / 60.0
        val x = mr * ux
        val y = mr * uy
        val z = mr * uz
        val xDot = (mvt * ux + rvdot * vx) * vkmpersec
        val yDot = (mvt * uy + rvdot * vy) * vkmpersec
        val zDot = (mvt * uz + rvdot * vz) * vkmpersec
        if (!(x + y + z + xDot + yDot + zDot).isFinite()) return null
        return State(Vec3(x, y, z), Vec3(xDot, yDot, zDot))
    }

    /** Scratch for the deep space corrections of one call: eccentricity, inclination, node, argument of perigee, mean anomaly and motion. */
    private class Mean(var e: Double, var i: Double, var node: Double, var argp: Double, var m: Double, var n: Double)

    /** The constants of dscom and dsinit. Immutable: the state of the resonance integrator lives in [secular]. */
    private inner class DeepSpace(epoch: Double, private val gsto: Double) {
        // Solar and lunar periodic coefficients.
        private val e3: Double
        private val ee2: Double
        private val se2: Double
        private val se3: Double
        private val sgh2: Double
        private val sgh3: Double
        private val sgh4: Double
        private val sh2: Double
        private val sh3: Double
        private val si2: Double
        private val si3: Double
        private val sl2: Double
        private val sl3: Double
        private val sl4: Double
        private val xgh2: Double
        private val xgh3: Double
        private val xgh4: Double
        private val xh2: Double
        private val xh3: Double
        private val xi2: Double
        private val xi3: Double
        private val xl2: Double
        private val xl3: Double
        private val xl4: Double
        private val zmol: Double
        private val zmos: Double

        // Secular rates and resonance terms.
        private val dedt: Double
        private val didt: Double
        private val dmdt: Double
        private val dnodt: Double
        private val domdt: Double
        private val irez: Int               // 0 none, 1 one day resonance, 2 half day
        private var d2201 = 0.0
        private var d2211 = 0.0
        private var d3210 = 0.0
        private var d3222 = 0.0
        private var d4410 = 0.0
        private var d4422 = 0.0
        private var d5220 = 0.0
        private var d5232 = 0.0
        private var d5421 = 0.0
        private var d5433 = 0.0
        private var del1 = 0.0
        private var del2 = 0.0
        private var del3 = 0.0
        private var xfact = 0.0
        private var xlamo = 0.0

        init {
            // dscom: items common to the secular and periodic terms, first for the sun and then for the moon.
            val nm = no
            val em = ecco
            val snodm = sin(nodeo)
            val cnodm = cos(nodeo)
            val sinomm = sin(argpo)
            val cosomm = cos(argpo)
            val sinim = sin(inclo)
            val cosim = cos(inclo)
            val emsq = em * em
            val betasq = 1.0 - emsq
            val rtemsq = sqrt(betasq)
            val day = epoch + 18261.5
            val xnodce = (4.5236020 - 9.2422029e-4 * day) % TWOPI
            val stem = sin(xnodce)
            val ctem = cos(xnodce)
            val zcosil = 0.91375164 - 0.03568096 * ctem
            val zsinil = sqrt(1.0 - zcosil * zcosil)
            val zsinhl = 0.089683511 * stem / zsinil
            val zcoshl = sqrt(1.0 - zsinhl * zsinhl)
            val gam = 5.8351514 + 0.0019443680 * day
            var zx = 0.39785416 * stem / zsinil
            val zy = zcoshl * ctem + 0.91744867 * zsinhl * stem
            zx = gam + atan2(zx, zy) - xnodce

            val sun = Body(
                0.1945905, -0.98088458, 0.91744867, 0.39785416, cnodm, snodm, 2.9864797e-6, nm, em, sinim, cosim, sinomm, cosomm, emsq, rtemsq,
            )
            val moon = Body(
                cos(zx), sin(zx), zcosil, zsinil, zcoshl * cnodm + zsinhl * snodm, snodm * zcoshl - cnodm * zsinhl, 4.7968065e-7,
                nm, em, sinim, cosim, sinomm, cosomm, emsq, rtemsq,
            )

            zmol = (4.7199672 + 0.22997150 * day - gam) % TWOPI
            zmos = (6.2565837 + 0.017201977 * day) % TWOPI
            se2 = 2.0 * sun.s1 * sun.s6
            se3 = 2.0 * sun.s1 * sun.s7
            si2 = 2.0 * sun.s2 * sun.z12
            si3 = 2.0 * sun.s2 * (sun.z13 - sun.z11)
            sl2 = -2.0 * sun.s3 * sun.z2
            sl3 = -2.0 * sun.s3 * (sun.z3 - sun.z1)
            sl4 = -2.0 * sun.s3 * (-21.0 - 9.0 * emsq) * ZES
            sgh2 = 2.0 * sun.s4 * sun.z32
            sgh3 = 2.0 * sun.s4 * (sun.z33 - sun.z31)
            sgh4 = -18.0 * sun.s4 * ZES
            sh2 = -2.0 * sun.s2 * sun.z22
            sh3 = -2.0 * sun.s2 * (sun.z23 - sun.z21)
            ee2 = 2.0 * moon.s1 * moon.s6
            e3 = 2.0 * moon.s1 * moon.s7
            xi2 = 2.0 * moon.s2 * moon.z12
            xi3 = 2.0 * moon.s2 * (moon.z13 - moon.z11)
            xl2 = -2.0 * moon.s3 * moon.z2
            xl3 = -2.0 * moon.s3 * (moon.z3 - moon.z1)
            xl4 = -2.0 * moon.s3 * (-21.0 - 9.0 * emsq) * ZEL
            xgh2 = 2.0 * moon.s4 * moon.z32
            xgh3 = 2.0 * moon.s4 * (moon.z33 - moon.z31)
            xgh4 = -18.0 * moon.s4 * ZEL
            xh2 = -2.0 * moon.s2 * moon.z22
            xh3 = -2.0 * moon.s2 * (moon.z23 - moon.z21)

            // dsinit: secular rates and the resonance terms.
            irez = when {
                nm >= 8.26e-3 && nm <= 9.24e-3 && em >= 0.5 -> 2
                nm > 0.0034906585 && nm < 0.0052359877 -> 1
                else -> 0
            }
            val ses = sun.s1 * ZNS * sun.s5
            val sis = sun.s2 * ZNS * (sun.z11 + sun.z13)
            val sls = -ZNS * sun.s3 * (sun.z1 + sun.z3 - 14.0 - 6.0 * emsq)
            val sghs = sun.s4 * ZNS * (sun.z31 + sun.z33 - 6.0)
            val equatorial = inclo < 5.2359877e-2 || inclo > PI - 5.2359877e-2
            var shs = if (equatorial) 0.0 else -ZNS * sun.s2 * (sun.z21 + sun.z23)
            if (sinim != 0.0) shs /= sinim
            val sgs = sghs - cosim * shs
            dedt = ses + moon.s1 * ZNL * moon.s5
            didt = sis + moon.s2 * ZNL * (moon.z11 + moon.z13)
            dmdt = sls - ZNL * moon.s3 * (moon.z1 + moon.z3 - 14.0 - 6.0 * emsq)
            val sghl = moon.s4 * ZNL * (moon.z31 + moon.z33 - 6.0)
            val shll = if (equatorial) 0.0 else -ZNL * moon.s2 * (moon.z21 + moon.z23)
            var domdtSum = sgs + sghl
            var dnodtSum = shs
            if (sinim != 0.0) {
                domdtSum -= cosim / sinim * shll
                dnodtSum += shll / sinim
            }
            domdt = domdtSum
            dnodt = dnodtSum
            val theta = gsto % TWOPI

            if (irez != 0) {
                val aonv = (nm / XKE).pow(X2O3)
                if (irez == 2) {
                    halfDayResonance(nm, aonv, sinim, cosim)
                    xlamo = (mo + nodeo + nodeo - theta - theta) % TWOPI
                    xfact = mdot + dmdt + 2.0 * (nodedot + dnodt - RPTIM) - no
                } else {
                    val g200 = 1.0 + emsq * (-2.5 + 0.8125 * emsq)
                    val g310 = 1.0 + 2.0 * emsq
                    val g300 = 1.0 + emsq * (-6.0 + 6.60937 * emsq)
                    val f220 = 0.75 * (1.0 + cosim) * (1.0 + cosim)
                    val f311 = 0.9375 * sinim * sinim * (1.0 + 3.0 * cosim) - 0.75 * (1.0 + cosim)
                    var f330 = 1.0 + cosim
                    f330 = 1.875 * f330 * f330 * f330
                    val del = 3.0 * nm * nm * aonv * aonv
                    del2 = 2.0 * del * f220 * g200 * 1.7891679e-6
                    del3 = 3.0 * del * f330 * g300 * 2.2123015e-7 * aonv
                    del1 = del * f311 * g310 * 2.1460748e-6 * aonv
                    xlamo = (mo + nodeo + argpo - theta) % TWOPI
                    xfact = mdot + (argpdot + nodedot) - RPTIM + dmdt + domdt + dnodt - no
                }
            }
        }

        private fun halfDayResonance(nm: Double, aonv: Double, sinim: Double, cosim: Double) {
            val em = ecco
            val emsq = em * em
            val eoc = em * emsq
            val cosisq = cosim * cosim
            val g201 = -0.306 - (em - 0.64) * 0.440
            val g211: Double
            val g310: Double
            val g322: Double
            val g410: Double
            val g422: Double
            val g520: Double
            if (em <= 0.65) {
                g211 = 3.616 - 13.2470 * em + 16.2900 * emsq
                g310 = -19.302 + 117.3900 * em - 228.4190 * emsq + 156.5910 * eoc
                g322 = -18.9068 + 109.7927 * em - 214.6334 * emsq + 146.5816 * eoc
                g410 = -41.122 + 242.6940 * em - 471.0940 * emsq + 313.9530 * eoc
                g422 = -146.407 + 841.8800 * em - 1629.014 * emsq + 1083.4350 * eoc
                g520 = -532.114 + 3017.977 * em - 5740.032 * emsq + 3708.2760 * eoc
            } else {
                g211 = -72.099 + 331.819 * em - 508.738 * emsq + 266.724 * eoc
                g310 = -346.844 + 1582.851 * em - 2415.925 * emsq + 1246.113 * eoc
                g322 = -342.585 + 1554.908 * em - 2366.899 * emsq + 1215.972 * eoc
                g410 = -1052.797 + 4758.686 * em - 7193.992 * emsq + 3651.957 * eoc
                g422 = -3581.690 + 16178.110 * em - 24462.770 * emsq + 12422.520 * eoc
                g520 = if (em > 0.715) -5149.66 + 29936.92 * em - 54087.36 * emsq + 31324.56 * eoc
                else 1464.74 - 4664.75 * em + 3763.64 * emsq
            }
            val g533: Double
            val g521: Double
            val g532: Double
            if (em < 0.7) {
                g533 = -919.22770 + 4988.6100 * em - 9064.7700 * emsq + 5542.21 * eoc
                g521 = -822.71072 + 4568.6173 * em - 8491.4146 * emsq + 5337.524 * eoc
                g532 = -853.66600 + 4690.2500 * em - 8624.7700 * emsq + 5341.4 * eoc
            } else {
                g533 = -37995.780 + 161616.52 * em - 229838.20 * emsq + 109377.94 * eoc
                g521 = -51752.104 + 218913.95 * em - 309468.16 * emsq + 146349.42 * eoc
                g532 = -40023.880 + 170470.89 * em - 242699.48 * emsq + 115605.82 * eoc
            }
            val sini2 = sinim * sinim
            val f220 = 0.75 * (1.0 + 2.0 * cosim + cosisq)
            val f221 = 1.5 * sini2
            val f321 = 1.875 * sinim * (1.0 - 2.0 * cosim - 3.0 * cosisq)
            val f322 = -1.875 * sinim * (1.0 + 2.0 * cosim - 3.0 * cosisq)
            val f441 = 35.0 * sini2 * f220
            val f442 = 39.3750 * sini2 * sini2
            val f522 = 9.84375 * sinim * (sini2 * (1.0 - 2.0 * cosim - 5.0 * cosisq) + 0.33333333 * (-2.0 + 4.0 * cosim + 6.0 * cosisq))
            val f523 = sinim * (4.92187512 * sini2 * (-2.0 - 4.0 * cosim + 10.0 * cosisq) + 6.56250012 * (1.0 + 2.0 * cosim - 3.0 * cosisq))
            val f542 = 29.53125 * sinim * (2.0 - 8.0 * cosim + cosisq * (-12.0 + 8.0 * cosim + 10.0 * cosisq))
            val f543 = 29.53125 * sinim * (-2.0 - 8.0 * cosim + cosisq * (12.0 + 8.0 * cosim - 10.0 * cosisq))
            var temp1 = 3.0 * nm * nm * aonv * aonv
            var temp = temp1 * 1.7891679e-6
            d2201 = temp * f220 * g201
            d2211 = temp * f221 * g211
            temp1 *= aonv
            temp = temp1 * 3.7393792e-7
            d3210 = temp * f321 * g310
            d3222 = temp * f322 * g322
            temp1 *= aonv
            temp = 2.0 * temp1 * 7.3636953e-9
            d4410 = temp * f441 * g410
            d4422 = temp * f442 * g422
            temp1 *= aonv
            temp = temp1 * 1.1428639e-7
            d5220 = temp * f522 * g520
            d5232 = temp * f523 * g532
            temp = 2.0 * temp1 * 2.1765803e-9
            d5421 = temp * f542 * g521
            d5433 = temp * f543 * g533
        }

        /** dspace: deep space secular effects and the resonance integrator, restarted from the epoch on every call. */
        fun secular(t: Double, mean: Mean) {
            val theta = (gsto + t * RPTIM) % TWOPI
            mean.e += dedt * t
            mean.i += didt * t
            mean.argp += domdt * t
            mean.node += dnodt * t
            mean.m += dmdt * t
            if (irez == 0) return

            var atime = 0.0
            var xni = no
            var xli = xlamo
            val delt = if (t > 0.0) STEP else -STEP
            var xndt: Double
            var xldot: Double
            var xnddt: Double
            while (true) {
                if (irez != 2) {
                    xndt = del1 * sin(xli - 0.13130908) + del2 * sin(2.0 * (xli - 2.8843198)) + del3 * sin(3.0 * (xli - 0.37448087))
                    xldot = xni + xfact
                    xnddt = del1 * cos(xli - 0.13130908) + 2.0 * del2 * cos(2.0 * (xli - 2.8843198)) + 3.0 * del3 * cos(3.0 * (xli - 0.37448087))
                    xnddt *= xldot
                } else {
                    val xomi = argpo + argpdot * atime
                    val x2omi = xomi + xomi
                    val x2li = xli + xli
                    xndt = d2201 * sin(x2omi + xli - G22) + d2211 * sin(xli - G22) +
                        d3210 * sin(xomi + xli - G32) + d3222 * sin(-xomi + xli - G32) +
                        d4410 * sin(x2omi + x2li - G44) + d4422 * sin(x2li - G44) +
                        d5220 * sin(xomi + xli - G52) + d5232 * sin(-xomi + xli - G52) +
                        d5421 * sin(xomi + x2li - G54) + d5433 * sin(-xomi + x2li - G54)
                    xldot = xni + xfact
                    xnddt = d2201 * cos(x2omi + xli - G22) + d2211 * cos(xli - G22) +
                        d3210 * cos(xomi + xli - G32) + d3222 * cos(-xomi + xli - G32) +
                        d5220 * cos(xomi + xli - G52) + d5232 * cos(-xomi + xli - G52) +
                        2.0 * (d4410 * cos(x2omi + x2li - G44) + d4422 * cos(x2li - G44) +
                            d5421 * cos(xomi + x2li - G54) + d5433 * cos(-xomi + x2li - G54))
                    xnddt *= xldot
                }
                if (abs(t - atime) < STEP) break
                xli += xldot * delt + xndt * STEP2
                xni += xndt * delt + xnddt * STEP2
                atime += delt
            }
            val ft = t - atime
            val nm = xni + xndt * ft + xnddt * ft * ft * 0.5
            val xl = xli + xldot * ft + xndt * ft * ft * 0.5
            mean.m = if (irez != 1) xl - 2.0 * mean.node + 2.0 * theta else xl - mean.node - mean.argp + theta
            mean.n = no + (nm - no)
        }

        /** dpper: lunar and solar long period periodics. */
        fun periodics(t: Double, mean: Mean) {
            var zm = zmos + ZNS * t
            var zf = zm + 2.0 * ZES * sin(zm)
            var sinzf = sin(zf)
            var f2 = 0.5 * sinzf * sinzf - 0.25
            var f3 = -0.5 * sinzf * cos(zf)
            val ses = se2 * f2 + se3 * f3
            val sis = si2 * f2 + si3 * f3
            val sls = sl2 * f2 + sl3 * f3 + sl4 * sinzf
            val sghs = sgh2 * f2 + sgh3 * f3 + sgh4 * sinzf
            val shs = sh2 * f2 + sh3 * f3
            zm = zmol + ZNL * t
            zf = zm + 2.0 * ZEL * sin(zm)
            sinzf = sin(zf)
            f2 = 0.5 * sinzf * sinzf - 0.25
            f3 = -0.5 * sinzf * cos(zf)
            val pe = ses + ee2 * f2 + e3 * f3
            val pinc = sis + xi2 * f2 + xi3 * f3
            val pl = sls + xl2 * f2 + xl3 * f3 + xl4 * sinzf
            var pgh = sghs + xgh2 * f2 + xgh3 * f3 + xgh4 * sinzf
            var ph = shs + xh2 * f2 + xh3 * f3
            mean.i += pinc
            mean.e += pe
            val sinip = sin(mean.i)
            val cosip = cos(mean.i)
            if (mean.i >= 0.2) {
                ph /= sinip
                pgh -= cosip * ph
                mean.argp += pgh
                mean.node += ph
                mean.m += pl
            } else {
                // Lyddane modification for low inclinations.
                val sinop = sin(mean.node)
                val cosop = cos(mean.node)
                val alfdp = sinip * sinop + ph * cosop + pinc * cosip * sinop
                val betdp = sinip * cosop - ph * sinop + pinc * cosip * cosop
                val xnoh = mean.node % TWOPI
                val xls = mean.m + mean.argp + pl + pgh + (cosip - pinc * sinip) * xnoh
                var node = atan2(alfdp, betdp)
                if (abs(xnoh - node) > PI) node += if (node < xnoh) TWOPI else -TWOPI
                mean.node = node
                mean.m += pl
                mean.argp = xls - mean.m - cosip * node
            }
        }
    }

    /** The terms of dscom for one perturbing body, the sun or the moon. */
    private class Body(
        zcosg: Double, zsing: Double, zcosi: Double, zsini: Double, zcosh: Double, zsinh: Double, cc: Double,
        nm: Double, em: Double, sinim: Double, cosim: Double, sinomm: Double, cosomm: Double, emsq: Double, rtemsq: Double,
    ) {
        val s1: Double
        val s2: Double
        val s3: Double
        val s4: Double
        val s5: Double
        val s6: Double
        val s7: Double
        val z1: Double
        val z2: Double
        val z3: Double
        val z11: Double
        val z12: Double
        val z13: Double
        val z21: Double
        val z22: Double
        val z23: Double
        val z31: Double
        val z32: Double
        val z33: Double

        init {
            val a1 = zcosg * zcosh + zsing * zcosi * zsinh
            val a3 = -zsing * zcosh + zcosg * zcosi * zsinh
            val a7 = -zcosg * zsinh + zsing * zcosi * zcosh
            val a8 = zsing * zsini
            val a9 = zsing * zsinh + zcosg * zcosi * zcosh
            val a10 = zcosg * zsini
            val a2 = cosim * a7 + sinim * a8
            val a4 = cosim * a9 + sinim * a10
            val a5 = -sinim * a7 + cosim * a8
            val a6 = -sinim * a9 + cosim * a10
            val x1 = a1 * cosomm + a2 * sinomm
            val x2 = a3 * cosomm + a4 * sinomm
            val x3 = -a1 * sinomm + a2 * cosomm
            val x4 = -a3 * sinomm + a4 * cosomm
            val x5 = a5 * sinomm
            val x6 = a6 * sinomm
            val x7 = a5 * cosomm
            val x8 = a6 * cosomm
            val betasq = 1.0 - emsq
            z31 = 12.0 * x1 * x1 - 3.0 * x3 * x3
            z32 = 24.0 * x1 * x2 - 6.0 * x3 * x4
            z33 = 12.0 * x2 * x2 - 3.0 * x4 * x4
            val y1 = 3.0 * (a1 * a1 + a2 * a2) + z31 * emsq
            val y2 = 6.0 * (a1 * a3 + a2 * a4) + z32 * emsq
            val y3 = 3.0 * (a3 * a3 + a4 * a4) + z33 * emsq
            z11 = -6.0 * a1 * a5 + emsq * (-24.0 * x1 * x7 - 6.0 * x3 * x5)
            z12 = -6.0 * (a1 * a6 + a3 * a5) + emsq * (-24.0 * (x2 * x7 + x1 * x8) - 6.0 * (x3 * x6 + x4 * x5))
            z13 = -6.0 * a3 * a6 + emsq * (-24.0 * x2 * x8 - 6.0 * x4 * x6)
            z21 = 6.0 * a2 * a5 + emsq * (24.0 * x1 * x5 - 6.0 * x3 * x7)
            z22 = 6.0 * (a4 * a5 + a2 * a6) + emsq * (24.0 * (x2 * x5 + x1 * x6) - 6.0 * (x4 * x7 + x3 * x8))
            z23 = 6.0 * a4 * a6 + emsq * (24.0 * x2 * x6 - 6.0 * x4 * x8)
            z1 = y1 + y1 + betasq * z31
            z2 = y2 + y2 + betasq * z32
            z3 = y3 + y3 + betasq * z33
            s3 = cc * (1.0 / nm)
            s2 = -0.5 * s3 / rtemsq
            s4 = s3 * rtemsq
            s1 = -15.0 * em * s4
            s5 = x1 * x3 + x2 * x4
            s6 = x2 * x3 + x1 * x4
            s7 = x2 * x4 - x1 * x3
        }
    }

    private companion object {
        const val TWOPI = 2.0 * PI
        const val DEG = PI / 180.0
        const val X2O3 = 2.0 / 3.0

        // WGS-72.
        const val MU = 398600.8
        const val RE = 6378.135
        val XKE = 60.0 / sqrt(RE * RE * RE / MU)
        const val J2 = 0.001082616
        const val J3 = -0.00000253881
        const val J4 = -0.00000165597
        const val J3OJ2 = J3 / J2

        // Sun and moon.
        const val ZNS = 1.19459e-5
        const val ZES = 0.01675
        const val ZNL = 1.5835218e-4
        const val ZEL = 0.05490

        // Resonance integrator.
        const val RPTIM = 4.37526908801129966e-3    // Earth rotation, rad/min
        const val STEP = 720.0
        const val STEP2 = 259200.0
        const val G22 = 5.7686396
        const val G32 = 0.95240898
        const val G44 = 1.8014998
        const val G52 = 1.0508330
        const val G54 = 4.4108898

        const val MAX_MINUTES = 100.0 * 365.25 * 1440.0

        fun xlcof(sini: Double, cosi: Double): Double {
            val divisor = if (abs(cosi + 1.0) > 1.5e-12) 1.0 + cosi else 1.5e-12
            return -0.25 * J3OJ2 * sini * (3.0 + 5.0 * cosi) / divisor
        }

        /** Greenwich mean sidereal time, rad. */
        fun gstime(jdut1: Double): Double {
            val tut1 = (jdut1 - 2451545.0) / 36525.0
            var temp = -6.2e-6 * tut1 * tut1 * tut1 + 0.093104 * tut1 * tut1 + (876600.0 * 3600 + 8640184.812866) * tut1 + 67310.54841
            temp = (temp * DEG / 240.0) % TWOPI
            return if (temp < 0.0) temp + TWOPI else temp
        }
    }
}
