package com.example.wsauto

import android.graphics.Bitmap

class Tile(val cx: Float, val cy: Float, val w: Float, val sig: IntArray, val bright: Float)
class TileScan(val board: List<Tile>, val tray: List<Tile>)

/**
 * Finds the light-lavender tiles of a "tile match" game on a screenshot, tells identical icons
 * apart by their colour fingerprint, and decides which tiles to tap next.
 */
object TileDetector {
    private const val S = 3            // work at 1/3 resolution
    private const val GRID = 8         // fingerprint = 8x8 average colours of the tile's centre

    private class Comp(var minX: Int, var maxX: Int, var minY: Int, var maxY: Int, var area: Int)

    fun detect(src: Bitmap): TileScan {
        val w = src.width / S
        val h = src.height / S
        val bmp = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        // 1) mask of "tile face" pixels: light and slightly bluish/lavender
        val mask = BooleanArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            mask[i] = minOf(r, g, b) >= 200 && b - r >= 5
        }

        // 2) connected components
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val comps = ArrayList<Comp>()
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            val c = Comp(start % w, start % w, start / w, start / w, 0)
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w
                val y = p / w
                c.area++
                if (x < c.minX) c.minX = x
                if (x > c.maxX) c.maxX = x
                if (y < c.minY) c.minY = y
                if (y > c.maxY) c.maxY = y
                if (x > 0 && mask[p - 1] && !seen[p - 1]) { seen[p - 1] = true; stack[sp++] = p - 1 }
                if (x < w - 1 && mask[p + 1] && !seen[p + 1]) { seen[p + 1] = true; stack[sp++] = p + 1 }
                if (y > 0 && mask[p - w] && !seen[p - w]) { seen[p - w] = true; stack[sp++] = p - w }
                if (y < h - 1 && mask[p + w] && !seen[p + w]) { seen[p + w] = true; stack[sp++] = p + w }
            }
            comps.add(c)
        }

        // 3) keep square-ish components that have the dark purple rim underneath (tiles, not clouds)
        val cands = comps.filter { c ->
            val bw = c.maxX - c.minX + 1
            val bh = c.maxY - c.minY + 1
            val ratio = bh.toFloat() / bw
            bw >= 14 && bh >= 14 && ratio in 0.75f..1.3f &&
                c.area >= 0.3f * bw * bh && hasRim(px, w, h, c)
        }
        if (cands.isEmpty()) return TileScan(emptyList(), emptyList())

        fun toTile(c: Comp): Tile {
            val bw = c.maxX - c.minX + 1
            val cx = (c.minX + c.maxX) / 2f
            val cy = (c.minY + c.maxY) / 2f
            var sum = 0f
            var n = 0
            for (y in c.minY..c.maxY) for (x in c.minX..c.maxX) {
                if (!mask[y * w + x]) continue
                val col = px[y * w + x]
                sum += (((col shr 16) and 255) + ((col shr 8) and 255) + (col and 255)) / 3f
                n++
            }
            return Tile(cx * S, cy * S, bw * S.toFloat(), signature(px, w, h, cx, cy, bw), if (n > 0) sum / n else 0f)
        }

        // The tray is the row of slots at the top of the screen; everything below it is the board.
        // (Tray tiles can be almost as big as board tiles, so size alone cannot tell them apart.)
        val trayLimit = src.height * 0.28f
        val trayC = cands.filter { (it.minY + it.maxY) / 2f * S < trayLimit }
        val boardAll = cands.filter { (it.minY + it.maxY) / 2f * S >= trayLimit }
        if (boardAll.isEmpty()) return TileScan(emptyList(), trayC.map { toTile(it) })
        val wMax = boardAll.maxOf { it.maxX - it.minX + 1 }
        val board = boardAll.filter { (it.maxX - it.minX + 1) >= 0.8f * wMax }.map { toTile(it) }
        return TileScan(board, trayC.map { toTile(it) })
    }

    private fun hasRim(px: IntArray, w: Int, h: Int, c: Comp): Boolean {
        val bw = c.maxX - c.minX + 1
        val x0 = c.minX + bw / 4
        val x1 = c.maxX - bw / 4
        var hit = 0
        var total = 0
        for (y in (c.maxY + 1)..(c.maxY + 8)) {
            if (y >= h) break
            for (x in x0..x1) {
                total++
                val col = px[y * w + x]
                val r = (col shr 16) and 255
                val b = col and 255
                if (b > 130 && r < 150 && b - r > 40) hit++
            }
        }
        return total > 0 && hit >= 0.25f * total
    }

    /** 8x8 grid of average RGB over the middle of the tile: same icon -> nearly same numbers. */
    private fun signature(px: IntArray, w: Int, h: Int, cx: Float, cy: Float, bw: Int): IntArray {
        val half = bw * 0.32f
        val out = IntArray(GRID * GRID * 3)
        for (gy in 0 until GRID) for (gx in 0 until GRID) {
            val xa = (cx - half + 2 * half * gx / GRID).toInt().coerceIn(0, w - 1)
            val xb = (cx - half + 2 * half * (gx + 1) / GRID).toInt().coerceIn(xa + 1, w)
            val ya = (cy - half + 2 * half * gy / GRID).toInt().coerceIn(0, h - 1)
            val yb = (cy - half + 2 * half * (gy + 1) / GRID).toInt().coerceIn(ya + 1, h)
            var r = 0; var g = 0; var b = 0; var n = 0
            for (y in ya until yb) for (x in xa until xb) {
                val c = px[y * w + x]
                r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255; n++
            }
            val k = (gy * GRID + gx) * 3
            if (n > 0) { out[k] = r / n; out[k + 1] = g / n; out[k + 2] = b / n }
        }
        return out
    }

    private fun dist(a: IntArray, b: IntArray): Float {
        var s = 0
        for (i in a.indices) s += Math.abs(a[i] - b[i])
        return s.toFloat() / a.size
    }

    private class Cluster(val rep: IntArray) {
        val free = ArrayList<Tile>()
        var tray = 0
    }

    /**
     * Which tiles to tap next (empty = nothing to do on this screen).
     * [attempt] > 0 means the previous taps changed nothing, so try the next-best plan.
     */
    fun choose(scan: TileScan, attempt: Int = 0): List<Tile> {
        if (scan.board.isEmpty()) return emptyList()
        // Tiles noticeably darker than the brightest are covered by another tile: not tappable.
        val maxB = scan.board.maxOf { it.bright }
        val free = scan.board.filter { it.bright >= maxB - 18f }

        val clusters = ArrayList<Cluster>()
        for (t in free.sortedBy { it.cy }) {   // upper tiles first
            val cl = clusters.firstOrNull { dist(it.rep, t.sig) < 14f } ?: Cluster(t.sig).also { clusters.add(it) }
            cl.free.add(t)
        }
        for (t in scan.tray) {
            clusters.minByOrNull { dist(it.rep, t.sig) }?.let { if (dist(it.rep, t.sig) < 20f) it.tray++ }
        }

        val plans = ArrayList<List<Tile>>()
        // 1) finish a set that is already partly in the tray
        clusters.filter { it.tray in 1..2 && it.free.size >= 3 - it.tray }
            .sortedByDescending { it.tray }.forEach { plans.add(it.free.take(3 - it.tray)) }
        // 2) three identical free tiles
        clusters.filter { it.free.size >= 3 }.forEach { plans.add(it.free.take(3)) }
        // 3) otherwise one tile of the type most likely to complete soon
        clusters.filter { it.free.isNotEmpty() }
            .sortedByDescending { it.tray * 2 + it.free.size }.forEach { plans.add(it.free.take(1)) }

        return if (plans.isEmpty()) emptyList() else plans[attempt % plans.size]
    }
}
