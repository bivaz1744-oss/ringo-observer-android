package com.cuptracker.guard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "com.cuptracker.guard.START"
        const val ACTION_STOP = "com.cuptracker.guard.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "cup_tracker_fresh"
        private const val NOTIFICATION_ID = 8051
        private const val TAG = "CupTrackerFresh"
    }

    private var windowManager: WindowManager? = null
    private var overlay: TrackingOverlay? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var controlView: View? = null
    private var controlParams: WindowManager.LayoutParams? = null
    @Volatile private var selectionArmed = false
    private val selectionTimeout = Runnable { if (selectionArmed) makeOverlayPassThrough() }
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private val mainHandler = Handler()
    @Volatile private var latestFrame: GrayFrame? = null
    @Volatile private var lastFrameAt = 0L
    @Volatile private var shuttingDown = false
    private var tracker: FeatureCupTracker? = null
    private val lock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                if (projection != null) return START_NOT_STICKY
                try {
                    startForegroundCompat()
                    val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                    val data = getConsentData(intent)
                    if (code != android.app.Activity.RESULT_OK || data == null) {
                        throw IllegalArgumentException("Android не передал разрешение на захват экрана")
                    }
                    startCapture(code, data)
                } catch (t: Throwable) {
                    if (t is VirtualMachineError || t is ThreadDeath) throw t
                    Log.e(TAG, "Не удалось начать захват экрана", t)
                    Toast.makeText(this, "Ошибка запуска: ${t.javaClass.simpleName}: ${t.message}", Toast.LENGTH_LONG).show()
                    stopSelf()
                }
            }
            else -> { stopSelf(); return START_NOT_STICKY }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun getConsentData(source: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) source.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else source.getParcelableExtra(EXTRA_RESULT_DATA)

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Cup Tracker Fresh", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = Intent(this, CaptureService::class.java).setAction(ACTION_STOP)
        val pending = PendingIntent.getService(
            this, 8052, stop, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Cup Tracker Fresh работает")
            .setContentText("Слежение за выбранным стаканчиком активно")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Остановить", pending).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        shuttingDown = false
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val w = metrics.widthPixels.coerceAtLeast(1)
        val h = metrics.heightPixels.coerceAtLeast(1)
        val density = metrics.densityDpi.coerceAtLeast(1)

        worker = HandlerThread("CupTrackerFreshFrames").also { it.start() }
        workerHandler = Handler(worker!!.looper)

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val active = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("Android не создал MediaProjection")
        projection = active
        active.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { if (!shuttingDown) stopSelf() }
        }, mainHandler)

        val imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = imageReader
        imageReader.setOnImageAvailableListener({ source -> consumeFrame(source) }, workerHandler)

        display = active.createVirtualDisplay(
            "CupTrackerFresh", w, h, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader.surface, null, workerHandler
        ) ?: throw IllegalStateException("Android не создал виртуальный экран")

        val view = TrackingOverlay(this) { x, y -> selectCup(x, y) }
        overlay = view
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                   else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Android 12 blocks touches through fully opaque NOT_TOUCHABLE overlays.
            // Keep the overlay below the obscuring-opacity threshold so game taps pass through.
            alpha = 0.60f
        }
        wm.addView(view, params)
        overlayParams = params

        // A small independent control strip remains clickable while the full-screen
        // drawing layer is non-touchable.
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setBackgroundColor(0xEE101522.toInt())
        }
        val choose = Button(this).apply {
            text = "Выбрать стаканчик"
            isAllCaps = false
            setOnClickListener { armSelection() }
        }
        val stop = Button(this).apply {
            text = "Стоп"
            isAllCaps = false
            setOnClickListener { stopSelf() }
        }
        controls.addView(choose)
        controls.addView(stop)
        val controlWindow = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(24)
        }
        wm.addView(controls, controlWindow)
        controlView = controls
        controlParams = controlWindow
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun armSelection() {
        val view = overlay ?: return
        val params = overlayParams ?: return
        if (tracker != null) {
            overlay?.setMessage("Стаканчик уже отмечен. Для нового выбора останови и запусти заново.")
            return
        }
        selectionArmed = true
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        try {
            windowManager?.updateViewLayout(view, params)
            overlay?.setMessage("СЕЙЧАС нажми один раз на стаканчик с шариком")
            mainHandler.removeCallbacks(selectionTimeout)
            mainHandler.postDelayed(selectionTimeout, 7000L)
        } catch (t: Throwable) {
            Log.e(TAG, "Не удалось включить выбор стаканчика", t)
            makeOverlayPassThrough()
        }
    }

    private fun selectCup(screenX: Float, screenY: Float) {
        selectionArmed = false
        mainHandler.removeCallbacks(selectionTimeout)
        val frame = latestFrame
        if (frame == null) {
            overlay?.setMessage("Кадр загружается. Нажми «Выбрать стаканчик» ещё раз.")
            makeOverlayPassThrough()
            return
        }
        synchronized(lock) {
            if (tracker == null) {
                val created = FeatureCupTracker.create(frame, screenX, screenY)
                if (created == null) {
                    mainHandler.post {
                        overlay?.setMessage("Не вижу деталей. Нажми «Выбрать стаканчик» и попробуй ещё раз.")
                    }
                } else {
                    tracker = created
                    val state = created.current()
                    mainHandler.post {
                        overlay?.setSelected(state)
                        overlay?.setMessage("Стаканчик отмечен. Касания снова проходят в игру.")
                    }
                }
            }
        }
        makeOverlayPassThrough()
    }

    private fun makeOverlayPassThrough() {
        selectionArmed = false
        mainHandler.removeCallbacks(selectionTimeout)
        val view = overlay ?: return
        val params = overlayParams ?: return
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try {
            windowManager?.updateViewLayout(view, params)
        } catch (t: Throwable) {
            Log.e(TAG, "Не удалось включить пропуск касаний", t)
        }
    }

    private fun consumeFrame(source: ImageReader) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameAt < 100L) {
            try { source.acquireLatestImage()?.close() } catch (_: Exception) {}
            return
        }
        val image = try { source.acquireLatestImage() } catch (e: Exception) {
            Log.w(TAG, "Не удалось получить кадр", e); return
        } ?: return
        lastFrameAt = now
        try {
            val frame = GrayFrame.from(image)
            latestFrame = frame
            val state = synchronized(lock) { tracker?.update(frame) }
            if (state != null) mainHandler.post {
                if (state.lost || state.confidence < 0.35f) {
                    overlay?.setMessage("НЕЯСНО: не могу подтвердить стаканчик")
                } else {
                    overlay?.setMessage("Слежение за отмеченным стаканчиком")
                }
                overlay?.setState(state)
            }
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is ThreadDeath) throw t
            Log.w(TAG, "Кадр пропущен, служба продолжает работу", t)
        } finally {
            try { image.close() } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        shuttingDown = true
        try { display?.release() } catch (_: Exception) {}
        display = null
        try { reader?.setOnImageAvailableListener(null, null); reader?.close() } catch (_: Exception) {}
        reader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        mainHandler.removeCallbacks(selectionTimeout)
        selectionArmed = false
        val controls = controlView
        controlView = null
        if (controls != null) try { windowManager?.removeView(controls) } catch (_: Exception) {}
        controlParams = null
        val view = overlay
        overlay = null
        if (view != null) try { windowManager?.removeView(view) } catch (_: Exception) {}
        overlayParams = null
        worker?.quitSafely()
        worker = null
        workerHandler = null
        latestFrame = null
        synchronized(lock) { tracker = null }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        super.onDestroy()
    }
}
