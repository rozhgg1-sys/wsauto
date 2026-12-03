package com.example.wsauto

import android.graphics.Bitmap

class Tile(val cx: Float, val cy: Float, val w: Float, val sig: IntArray, val bright: Float, val covers: Int = 0)
class TileScan(val board: List<Tile>, val tray: List<Tile>)

/** [needPowerUp] = no safe tap exists; [taps] is then only a last-resort tap. */
class Move(val taps: List<Tile>, val needPowerUp: Boolean = false)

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

        // Pieces of tiles that are partly hidden: tapping a free tile next to many of them uncovers more.
        val partials = comps.filter {
            it !in cands && it.area >= 25 && (it.maxX - it.minX + 1) >= 6 && (it.maxY - it.minY + 1) >= 6
        }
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
            val reach = bw / 2f + bw * 0.55f
            val covers = partials.count { pc ->
                val pcx = (pc.minX + pc.maxX) / 2f
                val pcy = (pc.minY + pc.maxY) / 2f
                Math.abs(pcx - cx) <= reach && Math.abs(pcy - cy) <= reach
            }
            return Tile(cx * S, cy * S, bw * S.toFloat(), signature(px, w, h, cx, cy, bw), if (n > 0) sum / n else 0f, covers)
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

    /** Best value reachable: 10 per set cleared minus final tray size; -1000 = lost. Only free tiles are used. */
    private fun search(tray: IntArray, free: IntArray, depth: Int, memo: HashMap<String, Int>): Int {
        val trayN = tray.sum()
        if (depth == 0) return -trayN
        val key = tray.joinToString(",") + "|" + free.joinToString(",") + "#" + depth
        memo[key]?.let { return it }
        if (memo.size > 30000) return -trayN
        var best = -trayN
        for (i in free.indices) {
            if (free[i] == 0) continue
            val nt = tray.copyOf()
            val nf = free.copyOf()
            nf[i]--
            nt[i]++
            var gain = 0
            if (nt[i] == 3) { nt[i] = 0; gain = 10 }
            if (nt.sum() >= TRAY_SIZE) continue          // tray full without a match = lost
            val v = gain + search(nt, nf, depth - 1, memo)
            if (v > best) best = v
        }
        memo[key] = best
        return best
    }

    private const val TRAY_SIZE = 7
    private const val DEPTH = 6

    /**
     * Picks the next move by looking a few taps ahead (only visible, free tiles are known).
     * [attempt] > 0 means the previous taps changed nothing, so try the next-best move.
     */
    fun choose(scan: TileScan, attempt: Int = 0): Move {
        if (scan.board.isEmpty()) return Move(emptyList())
        // Tiles noticeably darker than the brightest are covered by another tile: not tappable.
        val maxB = scan.board.maxOf { it.bright }
        val free = scan.board.filter { it.bright >= maxB - 18f }

        val clusters = ArrayList<Cluster>()
        for (t in free.sortedBy { it.cy }) {
            val cl = clusters.firstOrNull { dist(it.rep, t.sig) < 14f } ?: Cluster(t.sig).also { clusters.add(it) }
            cl.free.add(t)
        }
        for (t in scan.tray) {
            clusters.minByOrNull { dist(it.rep, t.sig) }?.let { if (dist(it.rep, t.sig) < 20f) it.tray++ }
        }
        if (clusters.isEmpty()) return Move(emptyList())

        // Tray tiles of types that are not on the free board still use up slots.
        val n = clusters.size
        val extra = (scan.tray.size - clusters.sumOf { it.tray }).coerceAtLeast(0)
        val trayVec = IntArray(n + 1) { if (it < n) clusters[it].tray else extra }
        val freeVec = IntArray(n + 1) { if (it < n) clusters[it].free.size else 0 }
        val occupied = trayVec.sum()

        val memo = HashMap<String, Int>()
        val ranked = ArrayList<Triple<Int, Int, Int>>()   // value, tie-break, cluster index
        for (i in 0 until n) {
            if (freeVec[i] == 0) continue
            val nt = trayVec.copyOf()
            val nf = freeVec.copyOf()
            nf[i]--
            nt[i]++
            var gain = 0
            if (nt[i] == 3) { nt[i] = 0; gain = 10 }
            if (nt.sum() >= TRAY_SIZE) continue          // would fill the tray without a match
            val v = gain + search(nt, nf, DEPTH - 1, memo)
            val tie = clusters[i].tray * 4 + (clusters[i].free.maxOfOrNull { it.covers } ?: 0)
            ranked.add(Triple(v, tie, i))
        }
        if (ranked.isEmpty()) {
            // Nothing safe: ask for a power-up; the single tap is only a fallback.
            return Move(listOfNotNull(free.minByOrNull { it.cy }), needPowerUp = true)
        }
        ranked.sortWith(compareByDescending<Triple<Int, Int, Int>> { it.first }.thenByDescending { it.second })

        val cl = clusters[ranked[attempt % ranked.size].third]
        val k = cl.tray
        val tiles = cl.free.sortedByDescending { it.covers }   // tiles that uncover the most first
        val need = (3 - k).coerceAtLeast(1)
        // Finish the whole set in one go when it is clearly possible and the tray has room.
        if (tiles.size >= need && occupied + need - 1 <= TRAY_SIZE - 1) {
            return Move(tiles.take(need))
        }
        return Move(tiles.take(1))
    }
}
