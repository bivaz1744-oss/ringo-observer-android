package com.example.cuptracker

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private val projectionRequest = 4102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4103)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(24))
            gravity = Gravity.TOP
            setBackgroundColor(0xFF101522.toInt())
        }
        val title = TextView(this).apply {
            text = "CUP TRACKER 4.1"
            textSize = 26f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 0, 0, dp(8))
        }
        val subtitle = TextView(this).apply {
            text = "Улучшенный экранный трекер стаканчиков"
            textSize = 15f
            setTextColor(0xFFB9C6D8.toInt())
            setPadding(0, 0, 0, dp(18))
        }
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFF75E7FF.toInt())
            setPadding(0, 0, 0, dp(18))
        }
        val permission = makeButton("1. Разрешить отображение поверх сайтов") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else refreshStatus()
        }
        val start = makeButton("2. Запустить захват экрана") {
            if (!Settings.canDrawOverlays(this)) {
                status.text = "Сначала разреши отображение поверх других приложений."
            } else {
                try {
                    val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    startActivityForResult(manager.createScreenCaptureIntent(), projectionRequest)
                } catch (e: Exception) {
                    Log.e("CupTracker", "Не удалось запросить захват экрана", e)
                    status.text = "Не удалось открыть окно разрешения Android. Перезапусти приложение."
                }
            }
        }
        val stop = makeButton("Остановить трекер") {
            stopService(Intent(this, ScreenTrackService::class.java))
            status.text = "Трекер остановлен."
        }
        val instructions = TextView(this).apply {
            text = "Как пользоваться\n\n" +
                "1) Открой игру в Chrome или другом приложении.\n" +
                "2) Вернись сюда и запусти захват экрана. Подтверди системное окно Android.\n" +
                "3) Переключись обратно в игру. Нажми на центры трёх стаканчиков: первым — на стаканчик, под которым шарик в начале, затем на два остальных.\n" +
                "4) После калибровки контуры будут сопровождать отмеченные стаканчики. При потере уверенности трекер покажет «НЕЯСНО», а не станет выдавать догадку за факт.\n\n" +
                "Остановить можно кнопкой в уведомлении или здесь. Точность зависит от скорости перемещения, перекрытий и качества изображения."
            textSize = 14f
            setTextColor(0xFFD7DFEA.toInt())
            setPadding(0, dp(18), 0, 0)
        }
        root.addView(title)
        root.addView(subtitle)
        root.addView(status)
        root.addView(permission, matchWrap())
        root.addView(start, matchWrap())
        root.addView(stop, matchWrap())
        root.addView(instructions, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setContentView(root)
    }

    private fun makeButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setOnClickListener { action() }
    }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(8)
    }

    private fun refreshStatus() {
        if (!::status.isInitialized) return
        status.text = if (Settings.canDrawOverlays(this)) {
            "Разрешение поверх других окон: есть. Можно запускать."
        } else {
            "Разрешение поверх других окон: ещё не выдано."
        }
    }

    @Deprecated("Deprecated in Android API, retained for compatibility with the screen-capture consent flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != projectionRequest) return
        if (resultCode != RESULT_OK || data == null) {
            status.text = "Разрешение на захват экрана не выдано."
            return
        }

        try {
            val service = Intent(this, ScreenTrackService::class.java).apply {
                action = ScreenTrackService.ACTION_START
                putExtra(ScreenTrackService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenTrackService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(service)
            } else {
                startService(service)
            }
            status.text = "Запускаю захват. Переключись в игру после появления уведомления."
        } catch (e: Exception) {
            Log.e("CupTracker", "Не удалось запустить службу захвата", e)
            status.text = if (e is SecurityException) {
                "Android запретил запуск захвата. Проверь разрешения и повтори запуск."
            } else {
                "Не удалось запустить службу захвата (" + e.javaClass.simpleName + ")."
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
