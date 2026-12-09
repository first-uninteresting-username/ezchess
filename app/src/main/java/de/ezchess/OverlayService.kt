package de.ezchess

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

class OverlayService : Service() {
    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "de.ezchess.STOP"
        const val TAG = "ezchess"
        @Volatile var running = false
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private lateinit var worker: Handler
    private lateinit var workerThread: HandlerThread
    private var projection: MediaProjection? = null
    private var capturer: Capturer? = null
    private lateinit var engine: Engine
    private lateinit var reader: PieceReader
    private val tracker = GameTracker()

    private lateinit var arrowView: ArrowView
    private lateinit var controls: LinearLayout
    private lateinit var button: TextView
    private lateinit var status: TextView
    private lateinit var controlParams: WindowManager.LayoutParams

    // worker-thread state
    private var rect: BoardRect? = null
    private var whiteBottom = true
    private var baseSig: IntArray? = null
    private var prevSig: IntArray? = null
    private var lastFind = 0L
    private var analysedFen: String? = null
    @Volatile private var paused = false
    @Volatile private var shownArrows: List<Arrow> = emptyList()
    @Volatile private var arrowsChangedAt = 0L
    @Volatile private var controlRect = Rect()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY
        startForegroundNotification()
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data) ?: run { stopSelf(); return START_NOT_STICKY }
        projection = mp
        running = true

        workerThread = HandlerThread("ezchess-worker").apply { start() }
        worker = Handler(workerThread.looper)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }, main)

        wm = getSystemService(WindowManager::class.java)
        @Suppress("DEPRECATION")
        val dm = DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
        capturer = Capturer(mp, dm.widthPixels, dm.heightPixels, dm.densityDpi)

        reader = PieceReader(loadTemplates(), builtinTemplates())
        reader.onLearned = { saveTemplates() }
        engine = Engine(this)
        engine.listener = { a -> onAnalysis(a) }
        setupWindows(dm)
        worker.postDelayed(tick, 500)
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- notification

    private fun startForegroundNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("overlay", "ezchess overlay", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "overlay")
            .setSmallIcon(R.drawable.ic_knight)
            .setContentTitle("ezchess is watching the board")
            .setContentText("Tap the floating knight to pause, long-press it to stop.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    // ---------------------------------------------------------------- windows

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    @SuppressLint("ClickableViewAccessibility")
    private fun setupWindows(dm: DisplayMetrics) {
        arrowView = ArrowView(this)
        val ap = WindowManager.LayoutParams(dm.widthPixels, dm.heightPixels,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START; x = 0; y = 0
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 31) alpha = 0.8f // max allowed for untrusted touch-through overlays
        }
        wm.addView(arrowView, ap)

        val size = dp(48f).toInt()
        button = TextView(this).apply {
            text = "♞"
            setTextColor(Color.WHITE)
            textSize = 26f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(40, 140, 80)); setStroke(dp(2f).toInt(), Color.WHITE) }
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
        status = TextView(this).apply {
            text = "looking for a board…"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(10f).toInt(), dp(4f).toInt(), dp(10f).toInt(), dp(4f).toInt())
            background = GradientDrawable().apply { cornerRadius = dp(12f); setColor(Color.argb(200, 20, 20, 20)) }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6f).toInt() }
            setOnClickListener { worker.post { flipSide() } }
        }
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(button); addView(status)
        }
        controlParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8f).toInt(); y = (dm.heightPixels * 0.12f).toInt()
        }
        wm.addView(controls, controlParams)
        controls.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateControlRect() }

        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false; var downAt = 0L
        val longPress = Runnable { if (!dragging) { Toast.makeText(this, "ezchess stopped", Toast.LENGTH_SHORT).show(); stopSelf() } }
        button.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = controlParams.x; startY = controlParams.y
                    dragging = false; downAt = SystemClock.uptimeMillis()
                    main.postDelayed(longPress, 700)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > dp(8f)) { dragging = true; main.removeCallbacks(longPress) }
                    if (dragging) {
                        controlParams.x = startX + (e.rawX - downX).toInt(); controlParams.y = startY + (e.rawY - downY).toInt()
                        wm.updateViewLayout(controls, controlParams)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    if (dragging) updateControlRect()
                    else if (e.actionMasked == MotionEvent.ACTION_UP && SystemClock.uptimeMillis() - downAt < 700) togglePause()
                }
            }
            true
        }
    }

    private fun updateControlRect() {
        val loc = IntArray(2)
        controls.getLocationOnScreen(loc)
        controlRect = Rect(loc[0], loc[1], loc[0] + controls.width, loc[1] + controls.height)
    }

    private fun togglePause() {
        paused = !paused
        (button.background as GradientDrawable).setColor(if (paused) Color.GRAY else Color.rgb(40, 140, 80))
        if (paused) {
            status.text = "paused"
            worker.post { engine.stop(); showArrows(emptyList()) }
        } else {
            status.text = "looking for a board…"
            worker.post { rect = null; analysedFen = null; tracker.reset() }
        }
    }

    @Volatile private var shownLayer: ArrowLayer? = null

    /** Renders the arrows into an exact pixel layer and shows it. */
    private fun showArrows(list: List<Arrow>, r: BoardRect? = rect, wb: Boolean = whiteBottom) {
        val layer = if (r == null) null else ArrowRaster.render(r, wb, list)
        shownArrows = list; shownLayer = layer; arrowsChangedAt = SystemClock.uptimeMillis()
        main.post { arrowView.setLayer(layer) }
    }

    private fun setStatus(s: String) = main.post { status.text = s }

    // ---------------------------------------------------------------- main loop (worker thread)

    private val tick = object : Runnable {
        override fun run() {
            try { step() } catch (e: Exception) { Log.e(TAG, "tick failed", e) }
            if (running) worker.postDelayed(this, 150)
        }
    }

    /**
     * Grab the screen and subtract our own arrows from it. Returns null right after the arrows
     * changed, because the frame may still show the previous ones.
     */
    private fun cleanFrame(): Img? {
        if (SystemClock.uptimeMillis() - arrowsChangedAt < 250) return null
        val layer = shownLayer
        val img = capturer?.grab() ?: return null
        if (layer != null) ArrowRaster.unblend(img, layer)
        return img
    }

    private fun step() {
        if (paused) return
        val r = rect
        if (r == null) {
            val now = SystemClock.uptimeMillis()
            if (now - lastFind < 600) return
            lastFind = now
            val img = cleanFrame() ?: return
            val found = BoardFinder.find(img)
            if (found == null) { setStatus("no board"); return }
            Log.i(TAG, "board at $found")
            rect = found
            analyse(img)
            return
        }
        val img = cleanFrame() ?: return
        val sig = signature(img, r)
        val base = baseSig
        if (base == null || !differs(sig, base)) { prevSig = null; return }
        // something on the board changed: wait until it stops moving (animations, dragging)
        val prev = prevSig
        prevSig = sig
        if (prev == null || differs(sig, prev)) return
        prevSig = null
        if (!BoardFinder.stillThere(img, r)) {
            val found = BoardFinder.find(img)
            if (found == null) { lost(); return }
            if (found != r) { rect = found; showArrows(shownArrows) }
        }
        analyse(img)
    }

    private var misses = 0
    private fun lost() {
        Log.i(TAG, "lost board (miss ${misses + 1})")
        // transient failures (animations, popups) are common: only give up after 3 in a row
        if (++misses < 3 && rect != null) { prevSig = null; baseSig = IntArray(64 * 64); return }
        misses = 0
        rect = null; baseSig = null; analysedFen = null
        engine.stop()
        showArrows(emptyList(), null)
        setStatus("no board")
    }

    private fun analyse(img: Img) {
        val r = rect ?: return
        val rec = reader.read(img, r)
        if (rec == null) { Log.i(TAG, "read failed"); lost(); return }
        misses = 0
        // a bad read (mid-animation, a popup over the board): ignore it and retry next tick
        if (!rec.isStart && (!Chess.plausible(rec.board) || (rec.confidence > 0.2f))) {
            Log.i(TAG, "rejected read ${Chess.placementFen(rec.board)} conf ${rec.confidence}")
            prevSig = null
            baseSig = IntArray(64 * 64) // force a retry
            return
        }
        whiteBottom = rec.whiteBottom
        baseSig = signature(img, r)
        if (rec.board.contentEquals(tracker.board) && analysedFen != null) return // only highlights/dots changed
        tracker.update(rec.board, rec.whiteBottom, rec.lastMoverWhite)
        val fen = tracker.fen()
        Log.i(TAG, "recognised ${Chess.placementFen(rec.board)} lastMoverWhite=${rec.lastMoverWhite} -> $fen (conf ${"%.3f".format(rec.confidence)})")
        if (fen == null) {
            analysedFen = null; engine.stop(); showArrows(emptyList())
            setStatus("can't read position — open a new game once to calibrate")
            return
        }
        if (fen != analysedFen) {
            analysedFen = fen
            pending = null
            showArrows(emptyList())
            setStatus("thinking…")
            engine.analyze(fen, rec.isStart)
        }
    }

    private fun flipSide() {
        if (tracker.board == null) return
        tracker.flipSide()
        val fen = tracker.fen() ?: return
        analysedFen = fen
        pending = null
        showArrows(emptyList())
        setStatus("thinking…")
        engine.analyze(fen, false)
    }

    private var lastPost = 0L
    private var pending: List<Arrow>? = null

    private fun onAnalysis(a: Analysis) {
        if (a.fen != analysedFen || paused) return
        val now = SystemClock.uptimeMillis()
        if (a.depth < 10 || (now - lastPost < 300 && a.depth < 30)) return
        lastPost = now
        val whiteToMove = a.fen.split(' ')[1] == "w"
        val myTurn = whiteToMove == whiteBottom
        val list = ArrayList<Arrow>()
        fun mv(uci: String, c: Int) = Arrow(Chess.parseSq(uci.substring(0, 2)), Chess.parseSq(uci.substring(2, 4)), c)
        val first = a.pv.getOrNull(0); val second = a.pv.getOrNull(1)
        if (myTurn) {
            second?.let { list.add(mv(it, ArrowRaster.OPPONENT)) }
            first?.let { list.add(mv(it, ArrowRaster.BEST)) }
        } else {
            first?.let { list.add(mv(it, ArrowRaster.OPPONENT)) }
            second?.let { list.add(mv(it, ArrowRaster.BEST)) }
        }
        // don't flip-flop: a changed suggestion must hold for two updates (first one shows at once)
        val show = when {
            shownArrows.isEmpty() -> true
            list == shownArrows -> false
            list == pending -> true
            else -> { pending = list; false }
        }
        if (show) { pending = null; post(list) }
        val turn = if (myTurn) "your move" else "their move"
        setStatus("${a.scoreText}  d${a.depth}  $turn ⇄")
    }

    private fun post(list: List<Arrow>) = worker.post { if (analysedFen != null) showArrows(list) }

    // ---------------------------------------------------------------- change detection

    /** 64x64 luminance samples over the board (8x8 per square). */
    private fun signature(img: Img, r: BoardRect): IntArray {
        val s = IntArray(64 * 64)
        val step = r.size / 64f
        for (y in 0 until 64) for (x in 0 until 64) {
            val c = img.at((r.x + (x + 0.5f) * step).toInt(), (r.y + (y + 0.5f) * step).toInt())
            s[y * 64 + x] = (((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10
        }
        return s
    }

    /** True if some square clearly changed (ignoring our floating controls and small move-hint dots). */
    private fun differs(a: IntArray, b: IntArray): Boolean {
        val r = rect ?: return true
        val cr = controlRect
        val step = r.size / 64f
        val counts = IntArray(64)
        for (y in 0 until 64) for (x in 0 until 64) {
            val i = y * 64 + x
            if (abs(a[i] - b[i]) < 35) continue
            if (cr.contains((r.x + (x + 0.5f) * step).toInt(), (r.y + (y + 0.5f) * step).toInt())) continue
            counts[(y / 8) * 8 + x / 8]++
        }
        return counts.any { it >= 10 }
    }

    // ---------------------------------------------------------------- templates

    private val templateFile get() = File(filesDir, "templates_v3.txt") // v3: brightness = mean luminance

    private fun loadTemplates(): MutableList<TemplateSet> = runCatching {
        templateFile.readText().split("===\n").filter { it.isNotBlank() }.map { TemplateSet.parse(it) }.toMutableList()
    }.getOrElse { ArrayList() }

    /** Shipped library: chess.com's default set plus the lichess piece sets. */
    private fun builtinTemplates(): List<TemplateSet> = runCatching {
        assets.open("piece_library.txt").bufferedReader().readText()
            .split("===\n").filter { it.isNotBlank() }.map { TemplateSet.parse(it) }
    }.getOrElse { emptyList() }

    private fun saveTemplates() {
        templateFile.writeText(reader.sets.joinToString("===\n") { it.serialize() })
        Log.i(TAG, "learned piece set (${reader.sets.size} stored)")
        setStatus("piece set learned ✓")
    }

    override fun onDestroy() {
        running = false
        runCatching { worker.removeCallbacksAndMessages(null); workerThread.quitSafely() }
        runCatching { engine.shutdown() }
        runCatching { capturer?.release() }
        runCatching { projection?.stop() }
        runCatching { wm.removeView(arrowView); wm.removeView(controls) }
        super.onDestroy()
    }
}
