package com.example.wsauto

import android.content.Context

/** Finds every dictionary word hidden in the grid (all 8 directions, any grid size). */
data class Placement(val word: String, val start: Cell, val end: Cell)

object WordFinder {
    private var dict: HashSet<String>? = null
    private val dirs = listOf(0 to 1, 1 to 0, 1 to 1, -1 to 1, 0 to -1, -1 to 0, -1 to -1, 1 to -1)

    private fun load(ctx: Context): HashSet<String> = dict ?: ctx.assets.open("words.txt")
        .bufferedReader().useLines { lines -> lines.mapTo(HashSet()) { it.trim().uppercase() } }
        .also { dict = it }

    fun findAll(ctx: Context, grid: List<CharArray>, minLen: Int = 3): List<String> {
        val d = load(ctx)
        val rows = grid.size
        val cols = grid.maxOf { it.size }
        val out = HashSet<String>()
        for (r in 0 until rows) for (c in 0 until cols) for ((dr, dc) in dirs) {
            val sb = StringBuilder()
            var rr = r
            var cc = c
            while (rr in 0 until rows && cc in 0 until cols) {
                val ch = grid[rr][cc]
                if (ch == '?') break
                sb.append(ch)
                if (sb.length >= minLen && d.contains(sb.toString())) out.add(sb.toString())
                rr += dr
                cc += dc
            }
        }
        return out.sortedWith(compareByDescending<String> { it.length }.thenBy { it })
    }

    /** Same search, but also returns where each word sits (for swiping it). */
    fun findPlacements(ctx: Context, grid: List<CharArray>, minLen: Int = 3): List<Placement> {
        val d = load(ctx)
        val rows = grid.size
        val cols = grid.maxOf { it.size }
        val out = ArrayList<Placement>()
        for (r in 0 until rows) for (c in 0 until cols) for ((dr, dc) in dirs) {
            val sb = StringBuilder()
            var rr = r
            var cc = c
            while (rr in 0 until rows && cc in 0 until cols) {
                val ch = grid[rr][cc]
                if (ch == '?') break
                sb.append(ch)
                if (sb.length >= minLen && d.contains(sb.toString())) out.add(Placement(sb.toString(), Cell(r, c), Cell(rr, cc)))
                rr += dr
                cc += dc
            }
        }
        return out
    }
}
