package com.example.wsauto

data class Cell(val r: Int, val c: Int)
data class Match(val start: Cell, val end: Cell, val mismatches: Int)

object Solver {
    private val dirs = listOf(0 to 1, 1 to 0, 1 to 1, -1 to 1, 0 to -1, -1 to 0, -1 to -1, 1 to -1)

    /**
     * All placements of [word], best first. '?' matches anything.
     * A placement may differ by up to [maxMismatch] letters (OCR errors like I/L, O/D).
     */
    fun findAll(grid: List<CharArray>, word: String, maxMismatch: Int = 1): List<Match> {
        val rows = grid.size
        val cols = grid.maxOf { it.size }
        val n = word.length
        val out = mutableListOf<Match>()
        for (r in 0 until rows) for (c in 0 until cols) for ((dr, dc) in dirs) {
            val er = r + dr * (n - 1)
            val ec = c + dc * (n - 1)
            if (er !in 0 until rows || ec !in 0 until cols) continue
            var bad = 0
            for (i in 0 until n) {
                val ch = grid[r + dr * i][c + dc * i]
                if (ch != '?' && ch != word[i]) { bad++; if (bad > maxMismatch) break }
            }
            if (bad <= maxMismatch) out.add(Match(Cell(r, c), Cell(er, ec), bad))
        }
        return out.sortedBy { it.mismatches }
    }
}
