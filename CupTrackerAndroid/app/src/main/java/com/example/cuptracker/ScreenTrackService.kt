package com.example.cuptracker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams

class ScreenTrackService : Service() {
    companion object {
        const val ACTION_START = "com.example.cuptracker.START"
        const val ACTION_STOP = "com.example.cuptracker.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "cup_tracker_channel"
        private const val NOTIFICATION_ID = 7151
    }

    private lateinit var windowManager: WindowManager
    private var overlay: CupOverlayView? = null
    private var overlayParams: LayoutParams? = null
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    @Volatile private var latestFrame: GrayFrame? = null
    @Volatile private var lastProcessedAt = 0L
    private val trackers = mutableListOf<CupTracker>()
    private val lock = Any()
    private val mainHandler = Handler(mainLooper)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
            if (data == null || resultCode == 0) {
                stopSelf()
                return START_NOT_STICKY
            }
            startForegroundCompat()
            startCapture(resultCode, data)
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Cup Tracker", NotificationManager.IMPORTANCE_LOW))
        }
        val stopIntent = Intent(this, ScreenTrackService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 7152, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Cup Tracker работает")
            .setContentText("Отметь стаканчик с шариком первым, затем два остальных")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Остановить", stopPending).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        worker = HandlerThread("CupTrackerCapture").also { it.start() }
        workerHandler = Handler(worker!!.looper)
        addOverlay()

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, mainHandler)

        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        reader?.setOnImageAvailableListener({ source -> processLatestImage(source) }, workerHandler)
        virtualDisplay = projection?.createVirtualDisplay(
            "CupTrackerDisplay", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface, null, workerHandler
        )
    }

    private fun addOverlay() {
        val view = CupOverlayView(this) { x, y -> registerCupTap(x, y) }
        overlay = view
        @Suppress("DEPRECATION")
        val overlayType = if (Build.VERSION.SDK_INT >= 26) LayoutParams.TYPE_APPLICATION_OVERLAY else LayoutParams.TYPE_PHONE
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
            overlayType,
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        overlayParams = params
        try { windowManager.addView(view, params) } catch (_: Exception) { stopSelf() }
    }

    private fun registerCupTap(x: Float, y: Float) {
        val frame = latestFrame
        if (frame == null) {
            overlay?.setMessage("Кадр ещё загружается — попробуй ещё раз")
            return
        }
        synchronized(lock) {
            if (trackers.size >= 3) return
            val tracker = CupTracker.create(frame, x, y, trackers.size + 1)
            if (tracker == null) {
                overlay?.setMessage("Нажми ближе к центру стаканчика")
                return
            }
            trackers.add(tracker)
            val count = trackers.size
            val snapshot = trackers.map { it.toPosition() }
            mainHandler.post {
                overlay?.setCalibrationCount(count)
                overlay?.setTracking(snapshot)
            }
            if (count == 3) mainHandler.post { makeOverlayPassThrough() }
        }
    }

    private fun makeOverlayPassThrough() {
        val view = overlay ?: return
        val params = overlayParams ?: return
        params.flags = params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        try { windowManager.updateViewLayout(view, params) } catch (_: Exception) { }
        view.setMessage("Голубой контур — предполагаемый стаканчик с шариком")
    }

    private fun processLatestImage(source: ImageReader) {
        val now = System.currentTimeMillis()
        if (now - lastProcessedAt < 120) {
            source.acquireLatestImage()?.close()
            return
        }
        val image = source.acquireLatestImage() ?: return
        lastProcessedAt = now
        try {
            val bitmap = imageToBitmap(image)
            val frame = GrayFrame.from(bitmap)
            bitmap.recycle()
            latestFrame = frame
            val positions = synchronized(lock) {
                trackers.forEach { it.update(frame) }
                trackers.map { it.toPosition() }
            }
            if (positions.isNotEmpty()) {
                mainHandler.post {
                    overlay?.setTracking(positions)
                    val selected = positions.firstOrNull { it.carriesBall }
                    if (selected?.lost == true) {
                        overlay?.setMessage("НЕЯСНО: стаканчик перекрыт или потерян")
                    } else {
                        overlay?.setMessage("Голубой контур: предполагаемый стаканчик с шариком")
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore a malformed frame without stopping the foreground service.
        } finally {
            image.close()
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val paddedWidth = rowStride / pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        val buffer = plane.buffer
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        if (cropped !== padded) padded.recycle()
        return cropped
    }

    override fun onDestroy() {
        try { virtualDisplay?.release() } catch (_: Exception) { }
        try { reader?.setOnImageAvailableListener(null, null); reader?.close() } catch (_: Exception) { }
        try { projection?.stop() } catch (_: Exception) { }
        try { overlay?.let { windowManager.removeView(it) } } catch (_: Exception) { }
        worker?.quitSafely()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
