package com.example.wsauto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.content.Intent
import android.graphics.PointF
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import kotlin.coroutines.resume

class SolverService : AccessibilityService() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var button: Button? = null
    private var job: Job? = null

    // Buttons to tap on "level complete" / reward screens (exact line text, upper-case).
    private val nextButtons = setOf(
        "NEXT", "NEXT LEVEL", "CONTINUE", "PLAY", "CLAIM", "COLLECT",
        "CLAIM REWARD", "COLLECT REWARD", "OK", "TAP TO CONTINUE",
        "RETRY", "TRY AGAIN", "REPLAY", "RESTART", "NO THANKS", "NO, THANKS", "SKIP"
    )

    private var panel: View? = null
    private var lastBeat = 0L

    private fun beat() { lastBeat = android.os.SystemClock.elapsedRealtime() }

    /**
     * Runs [body] and restarts it if it makes no progress for 25 s (or ever ends by itself),
     * so the loop cannot stop silently while the button still says STOP.
     */
    private fun supervised(body: suspend () -> Unit): Job = scope.launch {
        while (isActive) {
            beat()
            val inner = launch { body() }
            while (inner.isActive) {
                delay(3000)
                if (android.os.SystemClock.elapsedRealtime() - lastBeat > 25000) {
                    inner.cancel()
                    toast("Restarting...")
                    break
                }
            }
            withTimeoutOrNull(5000) { inner.join() }
            delay(500)
        }
    }
    private var tilesButton: Button? = null
    private var blocksButton: Button? = null

    override fun onServiceConnected() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val start = Button(this).apply {
            text = "START"
            setOnClickListener { toggle() }
        }
        val list = Button(this).apply {
            text = "WORDS"
            setOnClickListener { showWords() }
        }
        val tiles = Button(this).apply {
            text = "TILES"
            setOnClickListener { toggleTiles() }
        }
        tilesButton = tiles
        val blocks = Button(this).apply {
            text = "BLOCKS"
            setOnClickListener { toggleBlocks() }
        }
        blocksButton = blocks
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(start)
            addView(list)
            addView(tiles)
            addView(blocks)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.START }
        wm.addView(row, lp)
        button = start
    }

    private fun hidePanel() {
        panel?.let { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) }
        panel = null
    }

    /** Lists every dictionary word that can be found in the current grid. Tap the list to close it. */
    private fun showWords() {
        if (panel != null) { hidePanel(); return }
        if (job?.isActive == true) { toast("Stop the loop first"); return }
        scope.launch {
            val bmp = screenshot() ?: return@launch toast("Screenshot failed")
            val p = GridParser.parse(ocr(bmp), bmp) ?: return@launch toast("Grid not found")
            val found = withContext(Dispatchers.Default) { WordFinder.findAll(this@SolverService, p.grid) }
            val inGame = p.words.toSet()
            val sb = StringBuilder("${found.size} words in this ${p.grid.size}x${p.grid[0].size} grid")
            sb.append("\n(* = in the game's list, tap to close)\n")
            sb.append("\nWord list read: ${p.words.joinToString(" ")}\n")
            sb.append("Still to find: ${if (p.remaining.isEmpty()) "-" else p.remaining.joinToString(" ")}\n")
            found.groupBy { it.length }.toSortedMap(compareByDescending { it }).forEach { (len, ws) ->
                sb.append("\n$len letters:\n")
                sb.append(ws.joinToString("   ") { if (it in inGame) "$it*" else it })
                sb.append("\n")
            }
            val dm = resources.displayMetrics
            val tv = TextView(this@SolverService).apply {
                text = sb.toString()
                setTextColor(Color.WHITE)
                textSize = 16f
                setPadding(32, 32, 32, 32)
                setOnClickListener { hidePanel() }
            }
            val sv = ScrollView(this@SolverService).apply {
                setBackgroundColor(0xEE222222.toInt())
                addView(tv)
            }
            val lp = WindowManager.LayoutParams(
                (dm.widthPixels * 0.92).toInt(), (dm.heightPixels * 0.6).toInt(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(sv, lp)
            panel = sv
        }
    }

    private fun toggle() {
        if (job?.isActive == true) {
            job?.cancel()
            resetButtons()
            toast("Stopped")
        } else {
            hidePanel()
            button?.text = "STOP"
            job = supervised { runLoop() }
        }
    }

    private var gamePackage: String? = null
    private var lastShot: Bitmap? = null

    private suspend fun ocr(bmp: Bitmap): Text =
        recognizer.process(InputImage.fromBitmap(bmp, 0)).await()

    private fun resetButtons() {
        button?.text = "START"
        tilesButton?.text = "TILES"
        blocksButton?.text = "BLOCKS"
    }

    private fun toggleBlocks() {
        if (job?.isActive == true) {
            job?.cancel()
            resetButtons()
            toast("Stopped")
        } else {
            hidePanel()
            blocksButton?.text = "STOP"
            job = supervised { blocksLoop() }
        }
    }

    /** Same reading twice (so animations are ignored); if it never settles, use the latest one. */
    private suspend fun stableBlocks(): Pair<Bitmap, BlockScan?>? {
        val seen = HashSet<String>()
        var lastBmp: Bitmap? = null
        var lastScan: BlockScan? = null
        repeat(6) {
            val bmp = screenshot()
            if (bmp == null) { delay(500); return@repeat }
            lastBmp = bmp
            val s = withContext(Dispatchers.Default) { BlockSolver.scan(bmp) }
            if (s == null) return bmp to null
            lastScan = s
            if (!seen.add(s.sig)) return bmp to s
            delay(450)
        }
        val b = lastBmp
        val s = lastScan
        return if (b != null) (b to s) else null
    }

    private suspend fun drag(a: PointF, b: PointF) =
        gesture(Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y) }, 600)

    private fun relaunchGame() {
        val pkg = gamePackage ?: return
        packageManager.getLaunchIntentForPackage(pkg)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(it)
        }
    }

    /**
     * 8x8 block puzzle: place the 3 pieces (planning for combos), repeat.
     * On game over press Skip, then Play. If it ever gets stuck it dismisses popups/ads and relaunches.
     */
    private suspend fun blocksLoop() {
        var idle = 0
        var quiet = 0          // rounds with nothing done
        var lastSig = ""
        var attempt = 0
        var streak = 0         // combo streak carried between sets of pieces
        try {
            while (true) {
                beat()
                try {
                    val got = stableBlocks()
                    if (got == null) {
                        quiet++
                        if (quiet >= 10) { performGlobalAction(GLOBAL_ACTION_BACK); quiet = 0; delay(1500) }
                        delay(1000)
                        continue
                    }
                    val (bmp, scan) = got
                    if (scan != null) {
                        val pkg = rootInActiveWindow?.packageName?.toString()
                        if (pkg != null && pkg != packageName && !pkg.contains("systemui")) gamePackage = pkg
                        // If nothing changed since the last round, the drops missed: nudge the lift offset.
                        if (scan.sig == lastSig) attempt++ else { attempt = 0; lastSig = scan.sig }
                        val plan = BlockSolver.plan(scan, streak)
                        if (plan.moves.isNotEmpty()) {
                            idle = 0
                            quiet = 0
                            val g = scan.geo
                            val lift = BlockSolver.LIFT + floatArrayOf(0f, -0.3f, 0.3f, -0.6f, 0.6f)[attempt % 5]
                            for (m in plan.moves) {
                                val fx = g.x0 + (m.c0 + m.piece.cols / 2f) * g.cell
                                val fy = g.y0 + (m.r0 + m.piece.rows) * g.cell + lift * g.cell
                                drag(m.piece.grab, PointF(fx, fy))
                                delay(900)
                            }
                            streak = plan.endStreak
                            delay(700)
                            continue
                        }
                    }
                    // Not a playable board (game over / revive / results / popup): press Skip, then Play.
                    val text = ocr(bmp)
                    if (tapButton(text)) { idle = 0; quiet = 0; streak = 0; delay(1800); continue }
                    idle++
                    quiet++
                    if (idle >= 3) {
                        // Skip and Play sit at about the same height, below the middle of the screen.
                        val dm = resources.displayMetrics
                        tap(PointF(dm.widthPixels * 0.5f, dm.heightPixels * 0.835f))
                        idle = 0
                    }
                    if (scan == null) {
                        // Stuck on something that is not the game (an ad, a popup, another app).
                        if (quiet == 6 || quiet == 12) { performGlobalAction(GLOBAL_ACTION_BACK); delay(1500) }
                        if (quiet >= 18) { relaunchGame(); quiet = 0; delay(4000) }
                    }
                    delay(1000)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    delay(1000)
                }
            }
        } finally {
            // buttons are reset by the stop handler
        }
    }

    private fun toggleTiles() {
        if (job?.isActive == true) {
            job?.cancel()
            resetButtons()
            toast("Stopped")
        } else {
            hidePanel()
            tilesButton?.text = "STOP"
            job = supervised { tileLoop() }
        }
    }

    /** Two screenshots in a row must agree, so animations ("Good!", ice, flying tiles) don't fool us. */
    private suspend fun stableScan(): Pair<Bitmap, TileScan>? {
        var prev: TileScan? = null
        var lastBmp: Bitmap? = null
        var lastScan: TileScan? = null
        repeat(6) {
            val bmp = screenshot()
            if (bmp == null) { delay(600); return@repeat }
            val scan = withContext(Dispatchers.Default) { TileDetector.detect(bmp) }
            lastBmp = bmp
            lastScan = scan
            val p = prev
            if (p != null && p.board.size == scan.board.size && p.tray.size == scan.tray.size) return bmp to scan
            prev = scan
            delay(450)
        }
        val b = lastBmp
        val s = lastScan
        return if (b != null && s != null) b to s else null
    }

    /** "3 tile match" games: plan a few moves ahead, tap sets of identical tiles, use power-ups if stuck. */
    private suspend fun tileLoop() {
        var idle = 0
        var first = true
        var lastKey = ""
        var attempt = 0
        val powerUsed = IntArray(3)   // wand, shuffle, undo: at most 2 uses each per level
        try {
            while (true) {
                beat()
                try {
                    val (bmp, scan) = stableScan() ?: run { delay(1000); null } ?: continue
                    if (first) { toast("Tiles: ${scan.board.size} on board, ${scan.tray.size} in tray"); first = false }
                    // If the counts did not change since the last round, the last taps did nothing:
                    // move on to the next-best move instead of repeating the same one.
                    val key = "${scan.board.size}/${scan.tray.size}"
                    if (key == lastKey) attempt++ else { attempt = 0; lastKey = key }
                    val mv = TileDetector.choose(scan, attempt)
                    if (mv.needPowerUp) {
                        // No safe tap left: use a power-up (bottom buttons) before the tray fills up.
                        val i = powerUsed.indexOfFirst { it < 2 }
                        if (i >= 0) {
                            powerUsed[i]++
                            val dm = resources.displayMetrics
                            val fx = floatArrayOf(0.503f, 0.723f, 0.283f)[i]
                            tap(PointF(dm.widthPixels * fx, dm.heightPixels * 0.912f))
                            delay(1800)
                            continue
                        }
                    }
                    val taps = mv.taps
                    if (taps.isNotEmpty()) {
                        idle = 0
                        for (t in taps) { tap(PointF(t.cx, t.cy)); delay(380) }
                        delay(700)
                        continue
                    }
                    // No tiles: level finished/failed or a popup. Press Next / Continue / Retry ...
                    powerUsed.fill(0)
                    val text = ocr(bmp)
                    if (tapButton(text)) { idle = 0; delay(2000); continue }
                    idle++
                    if (idle >= 4) {
                        val dm = resources.displayMetrics
                        tap(PointF(dm.widthPixels / 2f, dm.heightPixels * 0.6f))
                        idle = 0
                    }
                    delay(1200)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    delay(1200)
                }
            }
        } finally {
            // buttons are reset by the stop handler
        }
    }

    private suspend fun runLoop() {
        // Letters seen over several OCR passes of the same level (majority vote, fixes misreads).
        var votes: Array<Array<MutableMap<Char, Int>>>? = null
        var voteKey = ""
        var idle = 0
        var stuckRounds = 0
        var lastRemaining = -1
        val tries = mutableMapOf<String, Int>()   // attempts per word on this level
        val picTried = mutableSetOf<String>()     // picture-mode swipes already done
        try {
            while (true) {
                beat()
                try {
                    // If the game was closed or we left it, bring it back.
                    val pkg = rootInActiveWindow?.packageName?.toString()
                    if (gamePackage != null && pkg != null && pkg != gamePackage &&
                        pkg != packageName && !pkg.contains("systemui")
                    ) {
                        packageManager.getLaunchIntentForPackage(gamePackage!!)?.let {
                            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(it)
                        }
                        delay(4000)
                        continue
                    }

                    val bmp = screenshot()
                    if (bmp == null) { delay(1500); continue }
                    lastShot = bmp
                    val text = ocr(bmp)
                    val p = GridParser.parse(text, bmp)
                    if (p == null) picTried.clear()

                    // Picture levels: the word list is images, so there is no text to read.
                    // Try every dictionary word found in the grid (the game ignores wrong ones).
                    if (p != null && p.words.isEmpty()) {
                        var swiped = 0
                        val cands = withContext(Dispatchers.Default) {
                            WordFinder.findPlacements(this@SolverService, p.grid)
                        }.sortedByDescending { it.word.length }
                        for (m in cands) {
                            val id = "${m.word}@${m.start.r},${m.start.c}-${m.end.r},${m.end.c}"
                            if (!picTried.add(id)) continue
                            if (covered(bmp, p, m)) continue     // already found (highlighted)
                            swipe(p.centers[m.start.r][m.start.c], p.centers[m.end.r][m.end.c], p.pitch)
                            swiped++
                            delay(600)
                        }
                        if (swiped > 0) { idle = 0; delay(1500); continue }
                    }

                    if (p != null && p.words.isNotEmpty()) {
                        if (gamePackage == null && pkg != null && pkg != packageName) gamePackage = pkg

                        // Merge letters from repeated reads of the same grid shape + word list.
                        val key = "${p.grid.size}x${p.grid[0].size}:" + p.words.sorted()
                        if (key != voteKey || votes == null) {
                            voteKey = key
                            votes = Array(p.grid.size) { Array(p.grid[0].size) { mutableMapOf<Char, Int>() } }
                            lastRemaining = -1; stuckRounds = 0
                            tries.clear()
                        }
                        for (r in p.grid.indices) for (c in p.grid[r].indices) {
                            val ch = p.grid[r][c]
                            if (ch != '?') votes!![r][c].merge(ch, 1, Int::plus)
                        }
                        for (r in p.grid.indices) for (c in p.grid[r].indices) {
                            votes!![r][c].maxByOrNull { it.value }?.let { p!!.grid[r][c] = it.key }
                        }

                        // Words we already tried several times without success are skipped,
                        // so one unreadable word can never freeze the loop.
                        val todo = p.remaining.filter { (tries[it] ?: 0) < 4 }
                        if (todo.isNotEmpty()) {
                            idle = 0
                            if (p.remaining.size == lastRemaining) stuckRounds++ else stuckRounds = 0
                            lastRemaining = p.remaining.size
                            // Allow wider fuzzy matching the longer we are stuck.
                            val fuzz = if (stuckRounds >= 2) 2 else 1
                            todo.forEach { tries[it] = (tries[it] ?: 0) + 1 }
                            solveRemaining(p, todo, fuzz)
                            delay(1200)
                            continue
                        }
                    }

                    // Level complete (or not a puzzle): press Next / Continue etc.
                    if (tapButton(text)) { idle = 0; delay(2000); continue }

                    idle++
                    if (idle >= 4) {
                        val dm = resources.displayMetrics
                        tap(PointF(dm.widthPixels / 2f, dm.heightPixels * 0.6f))
                        idle = 0
                    }
                    delay(1500)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    delay(1500)
                }
            }
        } finally {
            // buttons are reset by the stop handler
        }
    }

    /** Swipes each still-unfound word; checks after every swipe whether it turned grey. */
    private suspend fun solveRemaining(p: Parsed, todo: List<String>, fuzz: Int) {
        for (w in todo) {
            val candidates = candidatesFor(p.grid, w, fuzz)
            for (m in candidates) {
                swipe(p.centers[m.start.r][m.start.c], p.centers[m.end.r][m.end.c], p.pitch)
                delay(500)
                val shot = screenshot() ?: continue
                val now = GridParser.parse(ocr(shot), shot)
                if (now != null && w !in now.remaining) break   // word accepted
            }
        }
    }

    /** Exact placements first, also trying the word without 1-2 stray end letters (icon read as a letter). */
    private fun candidatesFor(grid: List<CharArray>, w: String, fuzz: Int): List<Match> {
        val variants = listOf(w, w.drop(1), w.dropLast(1), w.drop(2), w.drop(1).dropLast(1), w.dropLast(2))
            .filter { it.length >= 3 }.distinct()
        for (v in variants) {
            val exact = Solver.findAll(grid, v, 0)
            if (exact.isNotEmpty()) return exact.take(4)
        }
        return Solver.findAll(grid, w, fuzz).take(4)
    }

    /** True if every cell of the placement already has a coloured highlight behind it. */
    private fun covered(bmp: Bitmap, p: Parsed, m: Placement): Boolean {
        val dr = Integer.signum(m.end.r - m.start.r)
        val dc = Integer.signum(m.end.c - m.start.c)
        for (i in m.word.indices) {
            val pt = p.centers[m.start.r + dr * i][m.start.c + dc * i]
            val x = (pt.x - p.pitch * 0.36f).toInt().coerceIn(0, bmp.width - 1)
            val y = pt.y.toInt().coerceIn(0, bmp.height - 1)
            val c = bmp.getPixel(x, y)
            if (Color.red(c) > 228 && Color.green(c) > 228 && Color.blue(c) > 228) return false
        }
        return true
    }

    private suspend fun tapButton(text: Text): Boolean {
        for (b in text.textBlocks) for (l in b.lines) {
            val t = l.text.trim().uppercase()
            val box = l.boundingBox ?: continue
            if (t in nextButtons) {
                tap(PointF(box.exactCenterX(), box.exactCenterY()))
                return true
            }
        }
        return false
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** Never waits more than 4 s: a lost callback must not freeze the whole loop. */
    private suspend fun screenshot(): Bitmap? {
        beat()
        return withTimeoutOrNull(4000) { screenshotRaw() }
    }

    private suspend fun screenshotRaw(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                r.hardwareBuffer.close()
                if (cont.isActive) cont.resume(soft)
            }
            override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
        })
    }

    /** Drags a->b, then keeps moving a little inside the last cell so the game registers it. */
    private suspend fun swipe(a: PointF, b: PointF, pitch: Float) {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val ox = dx / len * pitch * 0.15f
        val oy = dy / len * pitch * 0.15f
        val path = Path().apply {
            moveTo(a.x, a.y)
            lineTo(b.x, b.y)
            lineTo(b.x + ox, b.y + oy)
        }
        gesture(path, 600)
    }

    private suspend fun tap(a: PointF) = gesture(Path().apply { moveTo(a.x, a.y) }, 60)

    /** Gestures also time out (duration + 2.5 s), so a swallowed gesture cannot hang the loop. */
    private suspend fun gesture(path: Path, duration: Long) {
        beat()
        withTimeoutOrNull(duration + 2500) { gestureRaw(path, duration) }
    }

    private suspend fun gestureRaw(path: Path, duration: Long) = suspendCancellableCoroutine<Unit> { cont ->
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(Unit) }
            override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(Unit) }
        }, null)
        if (!ok && cont.isActive) cont.resume(Unit)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
