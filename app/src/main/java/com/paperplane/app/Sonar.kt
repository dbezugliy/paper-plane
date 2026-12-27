package com.paperplane.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** A flat sonar screen drawn with plain characters: an arm sweeps around, and echoes light up and flicker out behind it. */
object Sonar {
    const val COLS = 43
    const val ROWS = 11
    /** Steps for one full sweep. */
    const val TURN = 28

    /** How bright a character is: the frame, the arm's trail, or the arm and its echoes. */
    enum class Glow { FRAME, TRAIL, BRIGHT }
    class Cell(val char: Char, val glow: Glow)

    fun frame(step: Int, seed: Int): List<List<Cell>> {
        val grid = List(ROWS) { r -> MutableList(COLS) { c -> cell(r, c, step) } }
        repeat(6) { i ->
            val at = random(seed, i, 0)
            val turns = step.toDouble() / TURN - at
            val lap = floor(turns).toInt()
            val age = turns - lap
            // The first lap has no echo until the arm has passed. Each later lap finds one somewhere else.
            if (lap < 0 || age > 0.55 || (age > 0.12 && step % 3 == 0)) return@repeat
            val far = 0.25 + 0.6 * random(seed, i, lap + 1)
            val c = (MIDDLE_C + cos(at * 2 * PI) * far * MIDDLE_C).roundToInt()
            val r = (MIDDLE_R + sin(at * 2 * PI) * far * MIDDLE_R).roundToInt()
            grid[r][c] = Cell(if (age < 0.12) '@' else if (age < 0.35) 'o' else '.', if (age < 0.35) Glow.BRIGHT else Glow.TRAIL)
        }
        return grid
    }

    private fun cell(r: Int, c: Int, step: Int): Cell {
        val x = (c - MIDDLE_C) / MIDDLE_C
        val y = (r - MIDDLE_R) / MIDDLE_R
        val far = hypot(x, y)
        if (r == MIDDLE_R.toInt() && c == MIDDLE_C.toInt()) return Cell('+', Glow.BRIGHT)
        if (far > 1.04) return Cell(' ', Glow.FRAME)
        if (far > 0.9) return Cell('.', Glow.FRAME)
        val turns = step.toDouble() / TURN - atan2(y, x) / (2 * PI)
        val age = turns - floor(turns)
        return when {
            age < 0.05 -> Cell('#', Glow.BRIGHT)
            age < 0.11 -> Cell('=', Glow.TRAIL)
            age < 0.18 -> Cell('-', Glow.TRAIL)
            age < 0.26 -> Cell('.', Glow.TRAIL)
            abs(far - 0.5) < 0.06 -> Cell('.', Glow.FRAME)
            else -> Cell(' ', Glow.FRAME)
        }
    }

    private fun random(a: Int, b: Int, c: Int) = java.util.Random((a * 31L + b) * 1_000_003L + c * 7919L).run { nextDouble(); nextDouble() }

    private const val MIDDLE_C = (COLS - 1) / 2.0
    private const val MIDDLE_R = (ROWS - 1) / 2.0
}
