package com.example.wsauto

import android.graphics.PointF
import com.google.mlkit.vision.text.Text

class Parsed(
    val grid: List<CharArray>,
    val centers: List<List<PointF>>,
    val words: List<String>
)

/** Works for any grid size: rows/columns are discovered from letter positions. */
object GridParser {

    private class Sym(val ch: Char, val x: Float, val y: Float, val h: Float)

    private fun groups(vals: List<Float>, tol: Float): List<List<Int>> {
        val idx = vals.indices.sortedBy { vals[it] }
        val res = mutableListOf<MutableList<Int>>()
        for (i in idx) {
            if (res.isEmpty() || vals[i] - vals[res.last().last()] > tol) res.add(mutableListOf(i))
            else res.last().add(i)
        }
        return res
    }

    fun parse(t: Text): Parsed? {
        val syms = mutableListOf<Sym>()
        val words = mutableListOf<String>()

        for (b in t.textBlocks) for (l in b.lines) for (e in l.elements) {
            val boxes = e.symbols.mapNotNull { it.boundingBox }
            val eb = e.boundingBox ?: continue
            val tight = boxes.size >= 2 &&
                (boxes.last().centerX() - boxes.first().centerX()).toFloat() / (boxes.size - 1) < eb.height() * 1.6f
            if (tight) {
                // Word-list entries (tightly spaced capitals). Anything else tight is UI text: ignore.
                if (e.text.length >= 2 && e.text.all { it in 'A'..'Z' }) words.add(e.text)
            } else {
                for (s in e.symbols) {
                    val bb = s.boundingBox ?: continue
                    val ch = s.text.firstOrNull() ?: continue
                    if (ch.isLetter()) syms.add(Sym(ch.uppercaseChar(), bb.exactCenterX(), bb.exactCenterY(), bb.height().toFloat()))
                }
            }
        }
        if (syms.size < 6) return null

        val medH = syms.map { it.h }.sorted()[syms.size / 2]
        val tol = medH * 0.6f

        // Rows: horizontal bands with >=3 letters (drops stray UI letters).
        val rowGroups = groups(syms.map { it.y }, tol).filter { it.size >= 3 }
        if (rowGroups.size < 2) return null
        val gridSyms = rowGroups.flatten().map { syms[it] }
        val rowOf = HashMap<Sym, Int>()
        rowGroups.forEachIndexed { ri, g -> g.forEach { rowOf[syms[it]] = ri } }

        // Columns: vertical bands.
        val colGroups = groups(gridSyms.map { it.x }, tol).filter { it.size >= 2 }
        if (colGroups.size < 2) return null
        val colOf = HashMap<Sym, Int>()
        colGroups.forEachIndexed { ci, g -> g.forEach { colOf[gridSyms[it]] = ci } }

        val rowY = rowGroups.map { g -> g.map { syms[it].y }.average().toFloat() }
        val colX = colGroups.map { g -> g.map { gridSyms[it].x }.average().toFloat() }

        val grid = List(rowY.size) { CharArray(colX.size) { '?' } }
        for (s in gridSyms) {
            val r = rowOf[s] ?: continue
            val c = colOf[s] ?: continue
            grid[r][c] = s.ch
        }
        val centers = List(rowY.size) { r -> List(colX.size) { c -> PointF(colX[c], rowY[r]) } }
        return Parsed(grid, centers, words.distinct())
    }
}
