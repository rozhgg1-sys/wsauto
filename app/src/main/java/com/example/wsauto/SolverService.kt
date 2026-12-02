package com.example.wsauto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import kotlin.coroutines.resume

class SolverService : AccessibilityService() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var button: Button? = null
    private var busy = false

    override fun onServiceConnected() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val b = Button(this).apply {
            text = "SOLVE"
            setOnClickListener { if (!busy) scope.launch { solve() } }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.START }
        wm.addView(b, lp)
        button = b
    }

    private suspend fun solve() {
        busy = true
        button?.text = "..."
        try {
            val bmp = screenshot() ?: return toast("Screenshot failed")
            val text = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
            val p = GridParser.parse(text) ?: return toast("Grid not found")
            var found = 0
            for (w in p.words) {
                val m = Solver.find(p.grid, w) ?: continue
                swipe(p.centers[m.first.r][m.first.c], p.centers[m.second.r][m.second.c])
                found++
                delay(300)
            }
            toast("${p.grid.size}x${p.grid[0].size} grid, solved $found/${p.words.size} words")
        } finally {
            busy = false
            button?.text = "SOLVE"
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private suspend fun screenshot(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                r.hardwareBuffer.close()
                cont.resume(soft)
            }
            override fun onFailure(errorCode: Int) { cont.resume(null) }
        })
    }

    private suspend fun swipe(a: PointF, b: PointF) = suspendCancellableCoroutine<Unit> { cont ->
        val path = Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350)).build()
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
