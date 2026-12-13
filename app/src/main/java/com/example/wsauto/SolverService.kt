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
        "RETRY", "TRY AGAIN", "REPLAY", "RESTART", "NO THANKS", "NO, THANKS", "SKIP",
        "PLAY AGAIN", "NEW GAME", "TAP TO PLAY"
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
    private var thndrButton: Button? = null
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
        val thndr = Button(this).apply {
            text = "THNDR"
            setOnClickListener { toggleThndr() }
        }
        thndrButton = thndr
        val blocks = Button(this).apply {
            text = "BLOCKS"
            setOnClickListener { toggleBlocks() }
        }
        blocksButton = blocks
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(start)
            addView(list)
            addView(blocks)
            addView(thndr)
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
        blocksButton?.text = "BLOCKS"
        thndrButton?.text = "THNDR"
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

    private suspend fun dispatchStroke(g: GestureDescription): Boolean = suspendCancellableCoroutine { cont ->
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    /**
     * Drags a -> b, then keeps the finger down at b for a moment. The dragged piece follows the finger
     * with a delay; releasing the instant the finger arrives drops it where it still is (short of the
     * target), which the game rejects. Holding lets it catch up first.
     */
    private suspend fun dragHold(a: PointF, b: PointF) {
        beat()
        val p1 = Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y) }
        val s1 = GestureDescription.StrokeDescription(p1, 0, 700, true)
        val done = withTimeoutOrNull(4000) { dispatchStroke(GestureDescription.Builder().addStroke(s1).build()) }
        if (done != true) return
        val p2 = Path().apply { moveTo(b.x, b.y); lineTo(b.x + 1f, b.y) }
        val s2 = s1.continueStroke(p2, 0, 700, false)
        withTimeoutOrNull(4000) { dispatchStroke(GestureDescription.Builder().addStroke(s2).build()) }
    }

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

    private fun toggleThndr() {
        if (job?.isActive == true) {
            job?.cancel()
            resetButtons()
            toast("Stopped")
        } else {
            hidePanel()
            thndrButton?.text = "STOP"
            job = supervised { thndrLoop() }
        }
    }

    /** Same reading twice (so animations are ignored); if it never settles, use the latest one. */
    private suspend fun stableThndr(): Pair<Bitmap, ThndrScan?>? {
        val seen = HashSet<String>()
        var lastBmp: Bitmap? = null
        var lastScan: ThndrScan? = null
        repeat(6) {
            val bmp = screenshot()
            if (bmp == null) { delay(500); return@repeat }
            lastBmp = bmp
            val s = withContext(Dispatchers.Default) { ThndrSolver.scan(bmp) }
            if (s == null) return bmp to null
            lastScan = s
            if (!seen.add(s.sig)) return bmp to s
            delay(450)
        }
        val b = lastBmp
        val s = lastScan
        return if (b != null) (b to s) else null
    }

    /**
     * THNDR 9x9 block puzzle: place the 3 pieces (rows, columns and 3x3 boxes clear), planning for combos
     * and orange bonus blocks. Level-up / result / game-over screens are handled by pressing their buttons.
     */
    private suspend fun thndrLoop() {
        var idle = 0
        var quiet = 0
        var lastSig = ""
        var attempt = 0
        var streak = 0
        // (finger below last row, finger left of piece centre) in cells: first the measured value, then nudges.
        val nudges = arrayOf(
            floatArrayOf(0f, 0f), floatArrayOf(-0.25f, 0f), floatArrayOf(0.25f, 0f),
            floatArrayOf(0f, 0.25f), floatArrayOf(0f, -0.25f), floatArrayOf(-0.25f, 0.25f), floatArrayOf(0.25f, -0.25f)
        )
        try {
            while (true) {
                beat()
                try {
                    val got = stableThndr()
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
                        // If nothing changed since the last round, the drops missed: nudge the finger offsets.
                        if (scan.sig == lastSig) attempt++ else { attempt = 0; lastSig = scan.sig }
                        val plan = ThndrSolver.plan(scan, streak)
                        if (plan.moves.isNotEmpty()) {
                            idle = 0
                            quiet = 0
                            val g = scan.geo
                            val nd = nudges[attempt % nudges.size]
                            for (m in plan.moves) {
                                val centerX = g.cx0 + (m.c0 + (m.piece.cols - 1) / 2f) * g.pitch
                                val lastRowY = g.cy0 + (m.r0 + m.piece.rows - 1) * g.pitch
                                val fx = centerX - (ThndrSolver.FINGER_LEFT + nd[1]) * g.pitch
                                val fy = lastRowY + (ThndrSolver.FINGER_BELOW + nd[0]) * g.pitch
                                dragHold(m.piece.grab, PointF(fx, fy))
                                delay(700)
                            }
                            streak = plan.endStreak
                            delay(700)
                            continue
                        }
                    }
                    // Not a playable board (level up / results / game over / popup): press its button.
                    val text = ocr(bmp)
                    if (tapButton(text)) { idle = 0; quiet = 0; streak = 0; delay(1800); continue }
                    idle++
                    quiet++
                    if (idle >= 3) {
                        val dm = resources.displayMetrics
                        tap(PointF(dm.widthPixels * 0.5f, dm.heightPixels * 0.835f))
                        idle = 0
                    }
                    if (scan == null) {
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
