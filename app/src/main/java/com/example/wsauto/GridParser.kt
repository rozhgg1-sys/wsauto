package com.example.wsauto

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import com.google.mlkit.vision.text.Text

class Parsed(
    val grid: List<CharArray>,
    val centers: List<List<PointF>>,
    val pitch: Float,
    val words: List<String>,
    /** words that are still dark (not yet found) */
    val remaining: List<String>
)

/** Works for any grid size: rows/columns are rebuilt as a regular lattice from letter positions. */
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

    /** Evenly spaced axis from clustered centers; fills columns/rows the OCR missed completely. */
    private fun lattice(centers: List<Float>): Pair<List<Float>, Float> {
        val s = centers.sorted()
        val diffs = s.zipWithNext { a, b -> b - a }
        val base = diffs.minOrNull() ?: return s to 1f
        val pitch = diffs.filter { it < base * 1.5f }.average().toFloat()
        val n = Math.round((s.last() - s.first()) / pitch) + 1
        return List(n) { s.first() + it * pitch } to pitch
    }

    private fun darkest(bmp: Bitmap, r: android.graphics.Rect): Int {
        var min = 255
        val x0 = r.left.coerceIn(0, bmp.width - 1); val x1 = r.right.coerceIn(0, bmp.width - 1)
        val y0 = r.top.coerceIn(0, bmp.height - 1); val y1 = r.bottom.coerceIn(0, bmp.height - 1)
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val p = bmp.getPixel(x, y)
                val l = (Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p)) / 10
                if (l < min) min = l
                x += 2
            }
            y += 2
        }
        return min
    }

    /** Word-list entries sit on a white card; the title banner ("PLACES TO LIVE") is orange. */
    private fun onWhiteCard(bmp: Bitmap, r: android.graphics.Rect): Boolean {
        val m = 6
        val pts = listOf(
            r.left - m to r.top - m, r.right + m to r.top - m,
            r.left - m to r.bottom + m, r.right + m to r.bottom + m
        )
        var white = 0
        for ((x, y) in pts) {
            if (x !in 0 until bmp.width || y !in 0 until bmp.height) continue
            val c = bmp.getPixel(x, y)
            if (Color.red(c) > 225 && Color.green(c) > 225 && Color.blue(c) > 225) white++
        }
        return white >= 3
    }

    fun parse(t: Text, bmp: Bitmap): Parsed? {
        val syms = mutableListOf<Sym>()
        val words = mutableListOf<String>()
        val remaining = mutableListOf<String>()

        for (b in t.textBlocks) for (l in b.lines) for (e in l.elements) {
            val boxes = e.symbols.mapNotNull { it.boundingBox }
            val eb = e.boundingBox ?: continue
            val tight = boxes.size >= 2 &&
                (boxes.last().centerX() - boxes.first().centerX()).toFloat() / (boxes.size - 1) < eb.height() * 1.6f
            if (tight) {
                // Keep only A-Z: a bonus icon next to a word (e.g. the compass) can be read as junk.
                val txt = e.text.filter { it in 'A'..'Z' }
                if (txt.length >= 2 && onWhiteCard(bmp, eb)) {
                    words.add(txt)
                    // Found words turn light grey; unfound ones stay black. Ignore the icon's pixels.
                    val letterBoxes = e.symbols
                        .filter { (it.text.firstOrNull() ?: ' ') in 'A'..'Z' }
                        .mapNotNull { it.boundingBox }
                    val dk = letterBoxes.minOfOrNull { darkest(bmp, it) } ?: darkest(bmp, eb)
                    if (dk < 110) remaining.add(txt)
                }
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

        // Keep bands that look like grid rows: at least 40% as many letters as the fullest band.
        val allRows = groups(syms.map { it.y }, tol)
        val maxRow = allRows.maxOf { it.size }
        val rowGroups = allRows.filter { it.size >= maxOf(2, (maxRow * 0.4).toInt()) }
        if (rowGroups.size < 2) return null
        val gridSyms = rowGroups.flatten().map { syms[it] }

        val allCols = groups(gridSyms.map { it.x }, tol)
        val maxCol = allCols.maxOf { it.size }
        val colGroups = allCols.filter { it.size >= maxOf(2, (maxCol * 0.4).toInt()) }
        if (colGroups.size < 2) return null

        val rowCenters = rowGroups.map { g -> g.map { syms[it].y }.average().toFloat() }
        val colCenters = colGroups.map { g -> g.map { gridSyms[it].x }.average().toFloat() }
        val (ys, pitchY) = lattice(rowCenters)
        val (xs, pitchX) = lattice(colCenters)

        val grid = List(ys.size) { CharArray(xs.size) { '?' } }
        for (s in gridSyms) {
            val r = ys.indices.minByOrNull { Math.abs(ys[it] - s.y) } ?: continue
            val c = xs.indices.minByOrNull { Math.abs(xs[it] - s.x) } ?: continue
            if (Math.abs(ys[r] - s.y) < pitchY / 2 && Math.abs(xs[c] - s.x) < pitchX / 2) grid[r][c] = s.ch
        }
        val centers = List(ys.size) { r -> List(xs.size) { c -> PointF(xs[c], ys[r]) } }
        return Parsed(grid, centers, minOf(pitchX, pitchY), words.distinct(), remaining.distinct())
    }
}
