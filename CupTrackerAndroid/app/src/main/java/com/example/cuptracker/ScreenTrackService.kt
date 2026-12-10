package com.example.cuptracker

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
import android.view.WindowManager.LayoutParams
import android.widget.Toast

class ScreenTrackService : Service() {
    companion object {
        const val ACTION_START = "com.example.cuptracker.START"
        const val ACTION_STOP = "com.example.cuptracker.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "cup_tracker_channel"
        private const val NOTIFICATION_ID = 7151
        private const val TAG = "CupTrackerService"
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
    @Volatile private var shuttingDown = false
    private val trackers = mutableListOf<CupTracker>()
    private val lock = Any()
    private val mainHandler = Handler(mainLooper)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (projection != null) return START_NOT_STICKY

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = getProjectionIntent(intent)
                if (resultCode != android.app.Activity.RESULT_OK || data == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                try {
                    // Android requires the foreground notification before MediaProjection is created.
                    startForegroundCompat()
                    startCapture(resultCode, data)
                } catch (e: Exception) {
                    failStart(e)
                }
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun getProjectionIntent(source: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) {
            source.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            source.getParcelableExtra(EXTRA_RESULT_DATA)
        }
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Cup Tracker", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val stopIntent = Intent(this, ScreenTrackService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            7152,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Cup Tracker 4.1 работает")
            .setContentText("Слежение активно. При потере объекта будет показано «НЕЯСНО».")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause,
                    "Остановить",
                    stopPending
                ).build()
            )
            .build()

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        shuttingDown = false
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val density = metrics.densityDpi.coerceAtLeast(1)

        worker = HandlerThread("CupTrackerCapture").also { it.start() }
        workerHandler = Handler(worker!!.looper)

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val activeProjection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("Android не выдал объект захвата экрана")
        projection = activeProjection

        activeProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (!shuttingDown) stopSelf()
            }
        }, mainHandler)

        // Two queued frames are enough because older frames are discarded on every callback.
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = imageReader
        imageReader.setOnImageAvailableListener({ source -> processLatestImage(source) }, workerHandler)

        val display = activeProjection.createVirtualDisplay(
            "CupTrackerDisplay",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader.surface,
            null,
            workerHandler
        ) ?: throw IllegalStateException("Android не создал виртуальный экран")

        virtualDisplay = display
        addOverlay()
    }

    private fun addOverlay() {
        val view = CupOverlayView(this) { x, y -> registerCupTap(x, y) }
        @Suppress("DEPRECATION")
        val overlayType = if (Build.VERSION.SDK_INT >= 26) {
            LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            LayoutParams.TYPE_PHONE
        }
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
            overlayType,
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        windowManager.addView(view, params)
        overlay = view
        overlayParams = params
    }

    private fun registerCupTap(x: Float, y: Float) {
        val frame = latestFrame
        if (frame == null) {
            overlay?.setMessage("Кадр загружается — попробуй ещё раз")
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
        try {
            windowManager.updateViewLayout(view, params)
            view.setMessage("Голубой контур — отмеченный стаканчик с шариком")
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось переключить слой в прозрачный режим", e)
            view.setMessage("Ошибка слоя. Останови и запусти трекер снова.")
        }
    }

    private fun processLatestImage(source: ImageReader) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastProcessedAt < 110L) {
            try {
                source.acquireLatestImage()?.close()
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось освободить пропущенный кадр", e)
            }
            return
        }

        val image = try {
            source.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "ImageReader не смог получить кадр", e)
            return
        } ?: return

        lastProcessedAt = now
        try {
            // Read the RGBA plane directly. This avoids allocating a full-size Bitmap and additional IntArray.
            val frame = GrayFrame.from(image)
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
                        overlay?.setMessage("Голубой контур: предполагаемое положение")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Кадр пропущен; служба продолжает работу", e)
        } finally {
            try {
                image.close()
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось закрыть кадр", e)
            }
        }
    }

    private fun failStart(error: Exception) {
        Log.e(TAG, "Не удалось запустить захват экрана", error)
        val message = if (error is SecurityException) {
            "Android отказал в захвате экрана. Запусти трекер заново и подтверди разрешение."
        } else {
            "Ошибка запуска захвата: " + error.javaClass.simpleName
        }
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        }
        cleanupCapture()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun cleanupCapture() {
        shuttingDown = true
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка освобождения виртуального экрана", e)
        }
        virtualDisplay = null

        try {
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка закрытия ImageReader", e)
        }
        reader = null

        try {
            projection?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Ошибка остановки MediaProjection", e)
        }
        projection = null

        val currentOverlay = overlay
        overlay = null
        overlayParams = null
        if (currentOverlay != null && ::windowManager.isInitialized) {
            try {
                windowManager.removeView(currentOverlay)
            } catch (e: Exception) {
                Log.w(TAG, "Ошибка удаления слоя", e)
            }
        }

        worker?.quitSafely()
        worker = null
        workerHandler = null
        latestFrame = null
        synchronized(lock) {
            trackers.clear()
        }
    }

    override fun onDestroy() {
        cleanupCapture()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
