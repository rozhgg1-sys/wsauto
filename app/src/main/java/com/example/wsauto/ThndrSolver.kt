package com.example.wsauto

import android.graphics.Bitmap
import android.graphics.PointF

/** Centre of cell (0,0) and the distance between neighbouring cell centres, in screen pixels. */
class ThndrGeo(val cx0: Float, val cy0: Float, val pitch: Float)

class ThndrPiece(
    val rows: Int,
    val cols: Int,
    val cells: List<Int>,          // r * cols + c of every filled cell
    val orange: List<Boolean>,     // same order as [cells]
    val grab: PointF               // where to put the finger down (a filled cell of the tray piece)
) {
    val sig: String get() = "${rows}x$cols:" + cells.joinToString(",") + ":" + orange.joinToString("") { if (it) "o" else "b" }
}

class ThndrScan(val board: BooleanArray, val orange: BooleanArray, val pieces: List<ThndrPiece>, val geo: ThndrGeo) {
    val sig: String
        get() = board.joinToString("") { if (it) "1" else "0" } + "|" + pieces.joinToString(";") { it.sig }
}

class ThndrMove(val piece: ThndrPiece, val r0: Int, val c0: Int)
class ThndrPlan(val moves: List<ThndrMove>, val endStreak: Int)

/**
 * "THNDR" block puzzle: 9x9 board, rows, columns AND 3x3 boxes clear when full (measured from a
 * screen recording). Orange blocks are bonus blocks: clearing them is worth extra, so the planner
 * likes lines/boxes that contain them.
 */
object ThndrSolver {
    const val N = 9
    private const val CELLS = N * N
    private const val BEAM = 20

    // Reference layout (870 x 1920 recording): cell (0,0) centre, pitch, tray scale.
    private const val CX0 = 80f / 870f
    private const val CY0 = 554f / 1920f
    private const val PITCH = 89f / 870f
    private const val TRAY_SCALE = 0.49f

    // Where the finger must be, relative to the piece it drags (measured):
    // the piece's centre sits about 0.25 cell to the right of the finger, and its last row's
    // centre about 1.2 cells above the finger.
    const val FINGER_BELOW = 1.2f
    const val FINGER_LEFT = 0.25f

    fun geo(w: Int, h: Int) = ThndrGeo(CX0 * w, CY0 * h, PITCH * w)

    private fun colored(c: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        return maxOf(r, g, b) >= 150 && maxOf(r, g, b) - minOf(r, g, b) > 100
    }

    /** Tray pieces are fully bright; a dimmed, see-through piece is not placeable (or being dragged). */
    private fun brightColored(c: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        return maxOf(r, g, b) >= 205 && maxOf(r, g, b) - minOf(r, g, b) > 100
    }

    private fun isOrange(c: Int): Boolean {
        val r = (c shr 16) and 255
        val g = (c shr 8) and 255
        val b = c and 255
        return r > 200 && g in 110..215 && b < 100
    }

    /** Board + pieces, or null when this screen is not a playable board with pieces to place. */
    fun scan(bmp: Bitmap): ThndrScan? {
        val g = geo(bmp.width, bmp.height)
        val board = BooleanArray(CELLS)
        val orange = BooleanArray(CELLS)
        val d = g.pitch * 0.16f
        for (r in 0 until N) for (c in 0 until N) {
            val cx = g.cx0 + c * g.pitch
            val cy = g.cy0 + r * g.pitch
            var n = 0
            var o = 0
            for (dx in floatArrayOf(-d, 0f, d)) for (dy in floatArrayOf(-d, 0f, d)) {
                val x = (cx + dx).toInt().coerceIn(0, bmp.width - 1)
                val y = (cy + dy).toInt().coerceIn(0, bmp.height - 1)
                val px = bmp.getPixel(x, y)
                if (colored(px)) { n++; if (isOrange(px)) o++ }
            }
            if (n >= 6) { board[r * N + c] = true; orange[r * N + c] = o * 2 > n }
        }
        val pieces = readPieces(bmp, g) ?: return null
        if (pieces.isEmpty()) return null
        return ThndrScan(board, orange, pieces, g)
    }

    /** null = something in the tray area is not a piece (buttons, popups): not a board screen. */
    private fun readPieces(bmp: Bitmap, g: ThndrGeo): List<ThndrPiece>? {
        val tcell = g.pitch * TRAY_SCALE
        val w = bmp.width
        val top = (bmp.height * 0.775f).toInt().coerceIn(0, bmp.height - 2)
        val bottom = (bmp.height * 0.985f).toInt().coerceIn(top + 1, bmp.height)
        val h = bottom - top
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, top, w, h)
        val mask = BooleanArray(w * h) { brightColored(px[it]) }

        // The tray has three fixed slots; split by slot so neighbouring pieces never merge.
        val bounds = intArrayOf(0, (w * 0.362f).toInt(), (w * 0.638f).toInt(), w)
        val out = ArrayList<ThndrPiece>()
        for (slot in 0 until 3) {
            var xa = -1
            var xb = -1
            for (x in bounds[slot] until bounds[slot + 1]) {
                var any = false
                for (y in 0 until h) if (mask[y * w + x]) { any = true; break }
                if (any) { if (xa < 0) xa = x; xb = x }
            }
            if (xa < 0 || xb - xa + 1 < tcell * 0.5f) continue
            var ya = h
            var yb = -1
            for (y in 0 until h) for (x in xa..xb) if (mask[y * w + x]) { if (y < ya) ya = y; if (y > yb) yb = y }
            if (yb < 0) continue
            val bw = xb - xa + 1
            val bh = yb - ya + 1
            // Find the (cols, rows) whose cells come out square; prefer the largest plausible cell.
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
            val orange = ArrayList<Boolean>()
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
                orange.add(isOrange(px[iy * w + ix]))
                val dd = Math.abs(sx - mx) + Math.abs(sy - my)
                if (dd < bestD) { bestD = dd; grab = PointF(sx, sy + top) }
            }
            if (cells.isEmpty() || grab == null) continue
            out.add(ThndrPiece(rows, cols, cells, orange, grab))
        }
        return out
    }

    // ---------- planning ----------

    /** Every row, column and 3x3 box as a list of cell indices. */
    private val units: List<IntArray> = run {
        val u = ArrayList<IntArray>()
        for (r in 0 until N) u.add(IntArray(N) { r * N + it })
        for (c in 0 until N) u.add(IntArray(N) { it * N + c })
        for (br in 0 until 3) for (bc in 0 until 3) u.add(IntArray(N) { (br * 3 + it / 3) * N + bc * 3 + it % 3 })
        u
    }

    private class State(
        val board: BooleanArray,
        val orange: BooleanArray,
        val moves: List<ThndrMove>,
        val streak: Int,
        val acc: Float,
        val rank: Float
    )

    private fun placementOk(board: BooleanArray, p: ThndrPiece, r0: Int, c0: Int): Boolean {
        for (cell in p.cells) {
            if (board[(r0 + cell / p.cols) * N + (c0 + cell % p.cols)]) return false
        }
        return true
    }

    /** Lines readiness: units that are one to three cells from full. */
    private fun readiness(b: BooleanArray): Float {
        var total = 0f
        for (u in units) {
            var missing = 0
            for (i in u) if (!b[i]) missing++
            if (missing in 1..3) total += (4 - missing) * 3f
        }
        return total
    }

    private fun eval(b: BooleanArray): Float {
        var filled = 0
        var trans = 0
        var isolated = 0
        for (r in 0 until N) for (c in 0 until N) {
            val f = b[r * N + c]
            if (f) filled++
            if (c + 1 < N && f != b[r * N + c + 1]) trans++
            if (r + 1 < N && f != b[(r + 1) * N + c]) trans++
            if (!f) {
                val up = r == 0 || b[(r - 1) * N + c]
                val down = r == N - 1 || b[(r + 1) * N + c]
                val left = c == 0 || b[r * N + c - 1]
                val right = c == N - 1 || b[r * N + c + 1]
                if (up && down && left && right) isolated++
            }
        }
        return -filled * 1.0f - trans * 1.2f - isolated * 12f + readiness(b)
    }

    /** Result of dropping a piece: new board, new orange map, lines cleared, orange cells cleared. */
    private class Drop(val board: BooleanArray, val orange: BooleanArray, val lines: Int, val orangeCleared: Int)

    private fun drop(board: BooleanArray, orange: BooleanArray, p: ThndrPiece, r0: Int, c0: Int): Drop {
        val nb = board.copyOf()
        val no = orange.copyOf()
        for ((k, cell) in p.cells.withIndex()) {
            val i = (r0 + cell / p.cols) * N + (c0 + cell % p.cols)
            nb[i] = true
            no[i] = p.orange[k]
        }
        var lines = 0
        val clear = BooleanArray(CELLS)
        for (u in units) {
            var full = true
            for (i in u) if (!nb[i]) { full = false; break }
            if (full) { lines++; for (i in u) clear[i] = true }
        }
        var oc = 0
        if (lines > 0) {
            for (i in 0 until CELLS) if (clear[i]) {
                if (no[i]) oc++
                nb[i] = false
                no[i] = false
            }
        }
        return Drop(nb, no, lines, oc)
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

    /**
     * Best ordered list of drops for the visible pieces. A placement that clears something extends the
     * combo streak (worth more the longer it gets), clearing orange bonus blocks is worth extra, and a
     * placement that clears nothing breaks the streak. [startStreak] carries over from the last set.
     */
    fun plan(scan: ThndrScan, startStreak: Int = 0): ThndrPlan {
        val pieces = scan.pieces
        var best: State? = null
        for (order in permutations(pieces.indices.toList())) {
            var states = listOf(State(scan.board, scan.orange, emptyList(), startStreak, 0f, 0f))
            for (idx in order) {
                val p = pieces[idx]
                val next = ArrayList<State>()
                for (st in states) {
                    for (r0 in 0..(N - p.rows)) for (c0 in 0..(N - p.cols)) {
                        if (!placementOk(st.board, p, r0, c0)) continue
                        val d = drop(st.board, st.orange, p, r0, c0)
                        val streak = if (d.lines > 0) st.streak + 1 else 0
                        var gain = 0f
                        if (d.lines > 0) gain = d.lines * 40f + (d.lines - 1) * 20f + streak * 30f + d.orangeCleared * 30f
                        else if (st.streak > 0) gain = -20f * st.streak
                        val acc = st.acc + gain
                        val alive = if (streak > 0) 25f + 5f * streak else 0f
                        next.add(State(d.board, d.orange, st.moves + ThndrMove(p, r0, c0), streak, acc, acc + eval(d.board) + alive))
                    }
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
        val b = best ?: return ThndrPlan(emptyList(), startStreak)
        return ThndrPlan(b.moves, b.streak)
    }
}
