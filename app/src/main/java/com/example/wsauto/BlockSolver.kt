package com.example.wsauto

import android.graphics.Bitmap
import android.graphics.PointF

class BlockGeo(val x0: Float, val y0: Float, val cell: Float)

class BlockPiece(
    val rows: Int,
    val cols: Int,
    val cells: List<Int>,      // r * cols + c of every filled cell
    val grab: PointF           // where to put the finger down (a filled cell of the piece in the tray)
) {
    val sig: String get() = "${rows}x$cols:" + cells.joinToString(",")
}

class BlockScan(val board: Long, val pieces: List<BlockPiece>, val geo: BlockGeo) {
    val sig: String get() = board.toString() + "|" + pieces.joinToString(";") { it.sig }
}

class BlockMove(val piece: BlockPiece, val r0: Int, val c0: Int)

/**
 * 8x8 "block puzzle" (1010!-style): reads the board and the 3 pieces from a screenshot,
 * plans where to drop them, and says where the finger must go.
 *
 * Geometry comes from a reference screenshot (1168 x 2576). Dragged pieces float LIFT cells
 * above the finger, centred on it (measured from a screen recording of the game).
 */
object BlockSolver {
    private const val N = 8
    private const val X0 = 62f / 1168f
    private const val CELL = 130.5f / 1168f
    private const val Y0 = 632f / 2576f
    private const val TRAY_SCALE = 0.491f
    const val LIFT = 1.75f
    private const val BEAM = 20

    fun geo(w: Int, h: Int) = BlockGeo(X0 * w, Y0 * h, CELL * w)

    private fun isColored(c: Int, minMax: Int, minSpread: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        return mx >= minMax && mx - mn >= minSpread
    }

    /** Board + pieces, or null when this screen is not a playable board with pieces to place. */
    fun scan(bmp: Bitmap): BlockScan? {
        val g = geo(bmp.width, bmp.height)
        var board = 0L
        for (r in 0 until N) for (c in 0 until N) {
            val cx = g.x0 + (c + 0.5f) * g.cell
            val cy = g.y0 + (r + 0.5f) * g.cell
            if (cellFilled(bmp, cx, cy)) board = board or (1L shl (r * N + c))
        }
        val pieces = readPieces(bmp, g) ?: return null
        if (pieces.isEmpty()) return null
        return BlockScan(board, pieces, g)
    }

    /** Filled = most of 9 sample points inside the cell are coloured (ignores small particles/popups). */
    private fun cellFilled(bmp: Bitmap, cx: Float, cy: Float): Boolean {
        var colored = 0
        for (d in intArrayOf(-12, 0, 12)) for (e in intArrayOf(-12, 0, 12)) {
            val x = (cx + d).toInt().coerceIn(0, bmp.width - 1)
            val y = (cy + e).toInt().coerceIn(0, bmp.height - 1)
            val c = bmp.getPixel(x, y)
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val bl = c and 255
            if (maxOf(r, g, bl) - minOf(r, g, bl) > 40) colored++
        }
        return colored >= 6
    }

    /** null = something in the tray area is not a piece (buttons, popups): not a board screen. */
    private fun readPieces(bmp: Bitmap, g: BlockGeo): List<BlockPiece>? {
        val tcell = g.cell * TRAY_SCALE
        val top = (g.y0 + 8.4f * g.cell).toInt().coerceIn(0, bmp.height - 2)
        val bottom = (g.y0 + 14.2f * g.cell).toInt().coerceIn(top + 1, bmp.height)
        val w = bmp.width
        val h = bottom - top
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, top, w, h)
        val mask = BooleanArray(w * h) { isColored(px[it], 150, 60) }

        val colHas = BooleanArray(w)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) colHas[x] = true

        val groups = ArrayList<IntArray>()
        var start = -1
        var last = -1
        for (x in 0 until w) {
            if (!colHas[x]) continue
            if (start < 0) start = x
            else if (x - last > tcell * 0.9f) { groups.add(intArrayOf(start, last)); start = x }
            last = x
        }
        if (start >= 0) groups.add(intArrayOf(start, last))

        val out = ArrayList<BlockPiece>()
        for (gr in groups) {
            val xa = gr[0]
            val xb = gr[1]
            if (xb - xa + 1 < tcell * 0.5f) continue            // specks
            var ya = h
            var yb = -1
            for (y in 0 until h) for (x in xa..xb) if (mask[y * w + x]) { if (y < ya) ya = y; if (y > yb) yb = y }
            if (yb < 0) continue
            // Tray pieces are scaled to fit, so long pieces (4-5 cells) have smaller cells than short ones.
            // Find the (cols, rows) whose cells come out square; prefer the largest plausible cell.
            val bw = xb - xa + 1
            val bh = yb - ya + 1
            var cols = 0
            var rows = 0
            var bestSize = 0f
            for (cc in 1..5) for (rr in 1..5) {
                val cw0 = bw / cc.toFloat()
                val ch0 = bh / rr.toFloat()
                val err = Math.abs(cw0 - ch0) / maxOf(cw0, ch0)
                val size = (cw0 + ch0) / 2f
                if (err < 0.12f && size <= tcell * 1.12f && size >= tcell * 0.45f && size > bestSize) {
                    bestSize = size; cols = cc; rows = rr
                }
            }
            if (cols == 0) return null
            val cw = bw / cols.toFloat()
            val ch = bh / rows.toFloat()
            val cells = ArrayList<Int>()
            var grab: PointF? = null
            var bestD = Float.MAX_VALUE
            val mx = (xa + xb) / 2f
            val my = (ya + yb) / 2f
            for (r in 0 until rows) for (c in 0 until cols) {
                val sx = xa + (c + 0.5f) * cw
                val sy = ya + (r + 0.5f) * ch
                val ix = sx.toInt().coerceIn(0, w - 1)
                val iy = sy.toInt().coerceIn(0, h - 1)
                if (!mask[iy * w + ix]) continue
                cells.add(r * cols + c)
                val d = Math.abs(sx - mx) + Math.abs(sy - my)
                if (d < bestD) { bestD = d; grab = PointF(sx, sy + top) }
            }
            if (cells.isEmpty() || grab == null) continue
            out.add(BlockPiece(rows, cols, cells, grab))
        }
        return out
    }

    // ---------- planning ----------

    private val rowMask = LongArray(N) { r -> 0xFFL shl (r * N) }
    private val colMask = LongArray(N) { c ->
        var m = 0L
        for (r in 0 until N) m = m or (1L shl (r * N + c))
        m
    }

    private class Placement(val r0: Int, val c0: Int, val mask: Long)
    private class State(val board: Long, val moves: List<BlockMove>, val streak: Int, val acc: Float, val rank: Float)

    private fun placements(p: BlockPiece): List<Placement> {
        val out = ArrayList<Placement>()
        for (r0 in 0..(N - p.rows)) for (c0 in 0..(N - p.cols)) {
            var m = 0L
            for (cell in p.cells) {
                val r = cell / p.cols
                val c = cell % p.cols
                m = m or (1L shl ((r0 + r) * N + (c0 + c)))
            }
            out.add(Placement(r0, c0, m))
        }
        return out
    }

    private fun at(b: Long, r: Int, c: Int): Boolean = ((b ushr (r * N + c)) and 1L) == 1L

    /**
     * Lines that are one to three cells from full (cells next to each other are easier to fill):
     * these are the chances to clear a line with the next piece and so keep a combo going.
     */
    private fun readiness(b: Long): Float {
        var total = 0f
        for (i in 0 until N) for (o in 0..1) {
            var first = -1
            var last = -1
            var count = 0
            for (k in 0 until N) {
                val filled = if (o == 0) at(b, i, k) else at(b, k, i)
                if (!filled) { if (first < 0) first = k; last = k; count++ }
            }
            if (count in 1..3) total += (4 - count) * 4f * (if (last - first + 1 == count) 1f else 0.5f)
        }
        return total
    }

    /** Higher is better: few filled cells, short boundary, no sealed holes, lines close to full. */
    private fun eval(b: Long): Float {
        val filled = java.lang.Long.bitCount(b)
        var trans = 0
        var isolated = 0
        for (r in 0 until N) for (c in 0 until N) {
            val f = at(b, r, c)
            if (c + 1 < N && f != at(b, r, c + 1)) trans++
            if (r + 1 < N && f != at(b, r + 1, c)) trans++
            if (!f) {
                val up = r == 0 || at(b, r - 1, c)
                val down = r == N - 1 || at(b, r + 1, c)
                val left = c == 0 || at(b, r, c - 1)
                val right = c == N - 1 || at(b, r, c + 1)
                if (up && down && left && right) isolated++
            }
        }
        return -filled * 1.0f - trans * 1.5f - isolated * 12f + readiness(b)
    }

    /** Removes every full row and column; returns the new board and how many lines went. */
    private fun clearLines(b: Long): Pair<Long, Int> {
        var clear = 0L
        var n = 0
        for (i in 0 until N) {
            if ((b and rowMask[i]) == rowMask[i]) { clear = clear or rowMask[i]; n++ }
            if ((b and colMask[i]) == colMask[i]) { clear = clear or colMask[i]; n++ }
        }
        return (b and clear.inv()) to n
    }

    private fun permutations(items: List<Int>): List<List<Int>> {
        if (items.size <= 1) return listOf(items)
        val out = ArrayList<List<Int>>()
        for (i in items.indices) {
            val rest = items.filterIndexed { j, _ -> j != i }
            for (p in permutations(rest)) out.add(listOf(items[i]) + p)
        }
        return out
    }

    class BlockPlan(val moves: List<BlockMove>, val endStreak: Int)

    /**
     * Best ordered list of drops for the visible pieces. Every placement that clears a line extends
     * the combo streak (worth more the longer it gets); a placement that clears nothing breaks it.
     * [startStreak] is the streak carried over from the previous set of pieces.
     */
    fun plan(scan: BlockScan, startStreak: Int = 0): BlockPlan {
        val pieces = scan.pieces
        val pl = pieces.map { placements(it) }
        var best: State? = null
        for (order in permutations(pieces.indices.toList())) {
            var states = listOf(State(scan.board, emptyList(), startStreak, 0f, 0f))
            for (idx in order) {
                val next = ArrayList<State>()
                for (st in states) for (p in pl[idx]) {
                    if ((st.board and p.mask) != 0L) continue
                    val (nb, lines) = clearLines(st.board or p.mask)
                    val streak = if (lines > 0) st.streak + 1 else 0
                    var gain = 0f
                    if (lines > 0) gain = lines * 40f + (lines - 1) * 20f + streak * 30f
                    else if (st.streak > 0) gain = -20f * st.streak
                    val acc = st.acc + gain
                    val alive = if (streak > 0) 25f + 5f * streak else 0f
                    next.add(State(nb, st.moves + BlockMove(pieces[idx], p.r0, p.c0), streak, acc, acc + eval(nb) + alive))
                }
                if (next.isEmpty()) continue            // this piece does not fit anywhere: skip it
                next.sortByDescending { it.rank }
                states = next.take(BEAM)
            }
            for (st in states) {
                val b = best
                if (b == null || st.moves.size > b.moves.size || (st.moves.size == b.moves.size && st.rank > b.rank)) best = st
            }
        }
        val b = best ?: return BlockPlan(emptyList(), startStreak)
        return BlockPlan(b.moves, b.streak)
    }
}
