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
    private var statusView: TextView? = null
    private var startButton: Button? = null
    private var projectionRequestInProgress = false
    private val projectionRequest = 4102

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        guarded("Создание главного экрана") {
            buildScreen()
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4103)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        guarded("Обновление статуса") { refreshStatus() }
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(24))
            gravity = Gravity.TOP
            setBackgroundColor(0xFF101522.toInt())
        }

        val title = TextView(this).apply {
            text = "CUP TRACKER 4.2"
            textSize = 26f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 0, 0, dp(8))
        }
        val subtitle = TextView(this).apply {
            text = "Экранный помощник для отслеживания стаканчиков"
            textSize = 15f
            setTextColor(0xFFB9C6D8.toInt())
            setPadding(0, 0, 0, dp(18))
        }
        val status = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFF75E7FF.toInt())
            setPadding(0, 0, 0, dp(18))
        }
        statusView = status

        val permission = makeButton("1. Разрешить отображение поверх приложений") {
            guarded("Открытие настроек разрешения") {
                if (!Settings.canDrawOverlays(this)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                    setStatus("Открыл настройки. Разреши показ поверх других приложений, затем вернись сюда.")
                } else {
                    refreshStatus()
                }
            }
        }

        val start = makeButton("2. Запустить захват экрана") {
            guarded("Запрос системного разрешения захвата") { requestScreenCapture() }
        }
        startButton = start

        val stop = makeButton("Остановить трекер") {
            guarded("Остановка трекера") {
                stopService(Intent(this, ScreenTrackService::class.java))
                setStatus("Трекер остановлен.")
            }
        }

        val instructions = TextView(this).apply {
            text = "Как пользоваться\n\n" +
                "1) Открой игру в Chrome или другом приложении.\n" +
                "2) Разреши отображение поверх других приложений.\n" +
                "3) Нажми «Запустить захват экрана» и подтверди системное окно Android.\n" +
                "4) Вернись в игру и нажми на центры трёх стаканчиков: первым — на стаканчик, под которым шарик был в начале, затем на два остальных.\n" +
                "5) Приложение будет сопровождать выбранные изображения. При потере уверенности оно покажет «НЕЯСНО».\n\n" +
                "Важно: это экспериментальное визуальное отслеживание, а не гарантия безошибочного определения шарика."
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
        refreshStatus()
    }

    private fun requestScreenCapture() {
        if (projectionRequestInProgress) {
            setStatus("Запрос уже открыт. Подтверди системное окно Android.")
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            setStatus("Сначала нажми кнопку 1 и разреши отображение поверх других приложений.")
            return
        }

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: throw IllegalStateException("Служба захвата экрана недоступна на этом устройстве")
        val captureIntent = manager.createScreenCaptureIntent()

        projectionRequestInProgress = true
        startButton?.isEnabled = false
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(captureIntent, projectionRequest)
            setStatus("Ожидаю подтверждение Android. Нажми «Начать сейчас» в системном окне.")
        } catch (t: Throwable) {
            projectionRequestInProgress = false
            startButton?.isEnabled = true
            throw t
        }
    }

    private fun makeButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setOnClickListener {
            guarded("Нажатие кнопки: $label", action)
        }
    }

    private fun matchWrap() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        }

    private fun refreshStatus() {
        val hasOverlay = Settings.canDrawOverlays(this)
        setStatus(
            if (hasOverlay) {
                "Разрешение поверх приложений: выдано. Можно запрашивать захват экрана."
            } else {
                "Разрешение поверх приложений: не выдано. Сначала нажми кнопку 1."
            }
        )
    }

    private fun setStatus(message: String) {
        statusView?.text = message
    }

    private inline fun guarded(operation: String, action: () -> Unit) {
        try {
            action()
        } catch (t: Throwable) {
            if (t is VirtualMachineError || t is ThreadDeath) throw t
            Log.e("CupTracker", "Сбой: $operation", t)
            projectionRequestInProgress = false
            startButton?.isEnabled = true
            val details = t.javaClass.simpleName + ": " + (t.message ?: "без дополнительного сообщения")
            val message = "Не удалось выполнить действие: $operation\nПричина: $details"
            if (statusView != null) {
                setStatus(message)
            } else {
                showStartupError(message)
            }
        }
    }

    private fun showStartupError(details: String) {
        try {
            val screen = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(28), dp(22), dp(24))
                setBackgroundColor(0xFF101522.toInt())
            }
            val title = TextView(this).apply {
                text = "Cup Tracker — ошибка запуска"
                textSize = 22f
                setTextColor(0xFFFFFFFF.toInt())
            }
            val text = TextView(this).apply {
                this.text = details
                textSize = 15f
                setTextColor(0xFFFFC6C6.toInt())
                setPadding(0, dp(16), 0, dp(18))
            }
            val retry = Button(this).apply {
                this.text = "Повторить запуск"
                setOnClickListener {
                    statusView = null
                    guarded("Повторное создание экрана") { buildScreen() }
                }
            }
            screen.addView(title)
            screen.addView(text)
            screen.addView(retry, matchWrap())
            setContentView(screen)
        } catch (fallbackError: Throwable) {
            Log.e("CupTracker", "Не удалось показать экран диагностики: $details", fallbackError)
        }
    }

    @Deprecated("Deprecated in Android API, retained for compatibility with the screen-capture consent flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != projectionRequest) return

        projectionRequestInProgress = false
        startButton?.isEnabled = true
        guarded("Обработка ответа Android на захват экрана") {
            if (resultCode != RESULT_OK || data == null) {
                setStatus("Разрешение на захват экрана не выдано. Нажми кнопку запуска и подтверди запрос.")
                return@guarded
            }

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
            setStatus("Захват запускается. Переключись в игру после появления уведомления.")
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
