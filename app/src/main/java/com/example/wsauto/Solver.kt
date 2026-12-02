package com.example.wsauto

data class Cell(val r: Int, val c: Int)

object Solver {
    private val dirs = listOf(0 to 1, 1 to 0, 1 to 1, -1 to 1, 0 to -1, -1 to 0, -1 to -1, 1 to -1)

    /** '?' in the grid = letter OCR missed; it matches anything. */
    fun find(grid: List<CharArray>, word: String): Pair<Cell, Cell>? {
        val rows = grid.size
        val cols = grid.maxOf { it.size }
        val n = word.length
        for (r in 0 until rows) for (c in 0 until cols) for ((dr, dc) in dirs) {
            val er = r + dr * (n - 1)
            val ec = c + dc * (n - 1)
            if (er !in 0 until rows || ec !in 0 until cols) continue
            var ok = true
            for (i in 0 until n) {
                val ch = grid[r + dr * i][c + dc * i]
                if (ch != '?' && ch != word[i]) { ok = false; break }
            }
            if (ok) return Cell(r, c) to Cell(er, ec)
        }
        return null
    }
}
