package com.safeloop.app

import kotlin.math.cos
import kotlin.math.sqrt

internal object PostureConfirmation {
    private const val GRAVITY = 9.81
    private val maxStableDeviationCos = cos(Math.toRadians(25.0))
    private val minChangeCos = cos(Math.toRadians(45.0))

    data class Sample(val atMs: Long, val axes: DoubleArray)

    fun changed(samples: List<Sample>, impactMs: Long): Boolean {
        val before = stableDirection(samples, impactMs - 800, impactMs - 200, minSpanMs = 400) ?: return false
        val after = stableDirection(samples, impactMs + 1800, impactMs + 2900, minSpanMs = 900) ?: return false
        return dot(before, after) <= minChangeCos
    }

    private fun stableDirection(samples: List<Sample>, fromMs: Long, toMs: Long, minSpanMs: Long): DoubleArray? {
        val window = samples.filter { it.atMs in fromMs..toMs }
        val usable = window.mapNotNull { sample ->
            val magnitude = norm(sample.axes)
            if (magnitude in 0.8 * GRAVITY..1.2 * GRAVITY) {
                Sample(sample.atMs, DoubleArray(3) { sample.axes[it] / magnitude })
            } else {
                null
            }
        }
        if (usable.size < 5) return null
        val sum = DoubleArray(3) { axis -> usable.sumOf { it.axes[axis] } }
        val length = norm(sum)
        if (length == 0.0) return null
        val direction = DoubleArray(3) { sum[it] / length }
        val aligned = usable.filter { dot(it.axes, direction) >= maxStableDeviationCos }
        if (aligned.size * 5 < window.size * 4) return null
        if (aligned.last().atMs - aligned.first().atMs < minSpanMs) return null
        if (aligned.zipWithNext().any { (before, after) -> after.atMs - before.atMs > 250 }) return null
        return direction
    }

    private fun norm(vector: DoubleArray): Double = sqrt(dot(vector, vector))

    private fun dot(a: DoubleArray, b: DoubleArray): Double = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
