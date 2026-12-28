package com.pocketquad.studio.studio

import kotlin.math.abs

/**
 * Duration-synced A <-> B camera + SliderONE S-curve trajectory engine for Android.
 */
class MotionEngine {
    data class MotionPoint(
        var pan: Double = 0.0,
        var tilt: Double = 0.0,
        var zoom: Double = 1.0,
        var slideCm: Double = 0.0
    )

    data class ReadySetup(
        val id: String,
        val name: String,
        val mode: String, // "relative_center", "keep_pan_tilt", "keep_angle_zoom", "absolute"
        val deltaPan: Double = 0.0,
        val pointA: MotionPoint = MotionPoint(-20.0, 0.0, 1.0, 1.0),
        val pointB: MotionPoint = MotionPoint(20.0, 0.0, 1.0, 11.0),
        val durationSec: Double = 15.0,
        val easing: String = "quintic",
        val loopMode: String = "once",
        val builtin: Boolean = true
    )

    var pointA = MotionPoint(-25.0, 0.0, 1.0, 1.0)
    var pointB = MotionPoint(25.0, 0.0, 1.0, 11.0)
    var durationSec: Double = 15.0
    var easing: String = "quintic"
    var loopMode: String = "once"
    var alignBeforeStart: Boolean = true
    var autoRecord: Boolean = false
    var ptzEnabled: Boolean = true
    var panLocked: Boolean = false
    var tiltLocked: Boolean = false
    var gotoLabel: String = ""

    var phase: String = "idle" // idle, aligning_a, running_ab, running_ba, goto
    var progress: Double = 0.0
    var elapsedSec: Double = 0.0

    val panScaleDegSec = 55.0
    val tiltScaleDegSec = 38.0

    private var outPanVel = 0.0
    private var outTiltVel = 0.0
    private var phaseStartedAtMs = 0L

    val builtinSetups = listOf(
        ReadySetup("pan-15", "Yavaş Sol → Sağ Reveal (15s)", "relative_center", deltaPan = 50.0, durationSec = 15.0),
        ReadySetup("micro-12", "Mikro Röportaj (12s Pinpon)", "relative_center", deltaPan = 24.0, pointA = MotionPoint(-12.0, 0.0, 1.4, 2.0), pointB = MotionPoint(12.0, 0.0, 1.4, 10.0), durationSec = 12.0, loopMode = "pingpong"),
        ReadySetup("zoom-12", "Yavaş Zoom-In 1x → 2x (12s)", "keep_angle_zoom", pointA = MotionPoint(0.0, 0.0, 1.0, 1.0), pointB = MotionPoint(0.0, 0.0, 2.0, 10.0), durationSec = 12.0),
        ReadySetup("combo-15", "Sinematik Pan + Zoom (15s)", "relative_center", deltaPan = 40.0, pointA = MotionPoint(-20.0, 0.0, 1.0, 1.0), pointB = MotionPoint(20.0, 0.0, 2.0, 12.0), durationSec = 15.0)
    )

    fun swapPoints() {
        val tmp = pointA.copy()
        pointA = pointB.copy()
        pointB = tmp
    }

    fun start(currentPan: Double, currentTilt: Double): String {
        val nearA = abs(wrap180(pointA.pan - currentPan)) <= 2.5 && abs(pointA.tilt - currentTilt) <= 2.5
        outPanVel = 0.0
        outTiltVel = 0.0
        progress = 0.0
        elapsedSec = 0.0
        phaseStartedAtMs = System.currentTimeMillis()
        phase = if (alignBeforeStart && !nearA) "aligning_a" else "running_ab"
        return phase
    }

    fun stop(): Boolean {
        val was = phase != "idle"
        phase = "idle"
        progress = 0.0
        elapsedSec = 0.0
        outPanVel = 0.0
        outTiltVel = 0.0
        return was
    }

    data class StepOutput(
        val panNorm: Double,
        val tiltNorm: Double,
        val zoomCmd: Double?,
        val beginRunAb: Boolean = false,
        val completed: Boolean = false
    )

    fun step(curPan: Double, curTilt: Double, dt: Double): StepOutput {
        if (phase == "idle") return StepOutput(0.0, 0.0, null)

        if (phase == "aligning_a") {
            val dp = wrap180(pointA.pan - curPan)
            val dtilt = pointA.tilt - curTilt
            val elapsedAlign = (System.currentTimeMillis() - phaseStartedAtMs) / 1000.0
            if ((abs(dp) < 1.8 && abs(dtilt) < 1.8) || elapsedAlign > 4.0) {
                phase = "running_ab"
                progress = 0.0
                elapsedSec = 0.0
                phaseStartedAtMs = System.currentTimeMillis()
                return StepOutput(0.0, 0.0, pointA.zoom, beginRunAb = true)
            }
            outPanVel = (dp / 22.0).coerceIn(-0.6, 0.6)
            outTiltVel = (dtilt / 18.0).coerceIn(-0.6, 0.6)
            return StepOutput(outPanVel, outTiltVel, pointA.zoom)
        }

        val forward = (phase == "running_ab")
        val from = if (forward) pointA else pointB
        val to = if (forward) pointB else pointA

        elapsedSec += dt
        val u = (elapsedSec / durationSec.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
        val (posFrac, velMult) = com.pocketquad.studio.protocol.EdelkroneSliderBle.evalCurve(u, easing)
        progress = posFrac

        val targetPan = wrap180(from.pan + wrap180(to.pan - from.pan) * posFrac)
        val targetTilt = from.tilt + (to.tilt - from.tilt) * posFrac
        val targetZoom = from.zoom + (to.zoom - from.zoom) * posFrac

        val ffPan = ((wrap180(to.pan - from.pan) / durationSec) * velMult) / panScaleDegSec
        val ffTilt = (((to.tilt - from.tilt) / durationSec) * velMult) / tiltScaleDegSec
        val errPan = wrap180(targetPan - curPan) / 18.0
        val errTilt = (targetTilt - curTilt) / 14.0

        outPanVel = rateLimit(outPanVel, (ffPan + errPan).coerceIn(-0.85, 0.85), 0.14)
        outTiltVel = rateLimit(outTiltVel, (ffTilt + errTilt).coerceIn(-0.85, 0.85), 0.14)

        if (u >= 1.0) {
            if (loopMode == "pingpong") {
                phase = if (forward) "running_ba" else "running_ab"
                elapsedSec = 0.0
                progress = 0.0
                return StepOutput(0.0, 0.0, to.zoom, beginRunAb = !forward)
            }
            phase = "idle"
            outPanVel = 0.0
            outTiltVel = 0.0
            return StepOutput(0.0, 0.0, to.zoom, completed = true)
        }

        return StepOutput(outPanVel, outTiltVel, targetZoom)
    }

    private fun rateLimit(cur: Double, target: Double, step: Double): Double {
        val d = target - cur
        return if (abs(d) <= step) target else cur + kotlin.math.sign(d) * step
    }

    private fun wrap180(deg: Double): Double {
        var d = (deg + 180.0) % 360.0
        if (d < 0) d += 360.0
        return d - 180.0
    }
}
