package com.harvest.clicky.util

import kotlin.math.abs

/**
 * Ported from CoordinateHelper.cs. Android has one real display (no multi-monitor,
 * no separate WPF-DIP layer) so this only does the Computer-Use-resolution <-> physical-pixel scaling.
 */
object CoordinateHelper {

    private val computerUseResolutions = listOf(
        1024 to 768,
        1280 to 800,
        1366 to 768,
    )

    fun detectComputerUseResolution(screenW: Int, screenH: Int): Pair<Int, Int> {
        val screenRatio = screenW.toDouble() / screenH
        var best = computerUseResolutions[0]
        var bestDiff = Double.MAX_VALUE
        for (res in computerUseResolutions) {
            val ratio = res.first.toDouble() / res.second
            val diff = abs(ratio - screenRatio)
            if (diff < bestDiff) {
                bestDiff = diff
                best = res
            }
        }
        return best
    }
}
