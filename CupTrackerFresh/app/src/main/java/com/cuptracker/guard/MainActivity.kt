package com.cuptracker.guard

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private var status: TextView? = null
    private var captureButton: Button? = null
    private var waitingForConsent = false
    private val requestCodeCapture = 5201

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 5202)
        }
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(0xFF101522.toInt())
        }
        val title = TextView(this).apply {
            text = "CUP TRACKER FRESH"
            textSize = 25f
            setTextColor(0xFFFFFFFF.toInt())
        }
        val subtitle = TextView(this).apply {
            text = "Отметь стаканчик с шариком один раз — помощник будет следить за ним."
            textSize = 16f
            setTextColor(0xFFB9C6D8.toInt())
            setPadding(0, dp(10), 0, dp(18))
        }
        val statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFF80DEEA.toInt())
            setPadding(0, 0, 0, dp(12))
        }
        status = statusText

        val permissionButton = makeButton("1. Разрешить поверх других приложений") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } else updateStatus()
        }
        val start = makeButton("2. Начать слежение") { requestCapture() }
        captureButton = start
        val stop = makeButton("Остановить слежение") {
            stopService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            setStatus("Слежение остановлено.")
        }

        val help = TextView(this).apply {
            text = "ПОРЯДОК РАБОТЫ\n\n" +
                "1. Открой игру и дождись момента, когда шарик виден под выбранным стаканчиком.\n" +
                "2. Нажми «Начать слежение» и подтверди системное окно Android.\n" +
                "3. Вернись в игру и один раз нажми примерно в центр стаканчика, под которым находится шарик.\n" +
                "4. Появится контур. Он будет перемещаться вместе с выбранным стаканчиком.\n\n" +
                "ВАЖНО\n" +
                "Приложение сопровождает именно отмеченный стаканчик по его видимым особенностям в кадрах. Если стаканчики полностью одинаковые, перекрывают друг друга, исчезают с экрана или резко меняют вид, однозначно определить их личность невозможно. В такой момент помощник покажет «НЕЯСНО», а не станет выдавать случайный ответ. Работоспособность зависит от игры, качества видео, скорости и перекрытий."
            textSize = 14f
            setTextColor(0xFFD7DFEA.toInt())
            setPadding(0, dp(18), 0, dp(12))
        }
        root.addView(title)
        root.addView(subtitle)
        root.addView(statusText)
        root.addView(permissionButton, buttonParams())
        root.addView(start, buttonParams())
        root.addView(stop, buttonParams())
        root.addView(help)
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        updateStatus()
    }

    private fun makeButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        setOnClickListener {
            try { action() } catch (t: Throwable) {
                if (t is VirtualMachineError || t is ThreadDeath) throw t
                setStatus("Ошибка: ${t.javaClass.simpleName}: ${t.message ?: "без описания"}")
                captureButton?.isEnabled = true
                waitingForConsent = false
            }
        }
    }

    private fun buttonParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(8) }

    private fun requestCapture() {
        if (waitingForConsent) return
        if (!Settings.canDrawOverlays(this)) {
            setStatus("Сначала выдай разрешение «поверх других приложений».")
            return
        }
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: throw IllegalStateException("Android не предоставил службу захвата экрана")
        waitingForConsent = true
        captureButton?.isEnabled = false
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), requestCodeCapture)
        setStatus("Подтверди системный запрос Android «Начать сейчас».")
    }

    @Deprecated("MediaProjection consent callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != requestCodeCapture) return
        waitingForConsent = false
        captureButton?.isEnabled = true
        if (resultCode != RESULT_OK || data == null) {
            setStatus("Захват экрана не разрешён. Нажми «Начать слежение» ещё раз.")
            return
        }
        try {
            val service = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(service)
            else startService(service)
            setStatus("Захват включён. Переключись в игру и отметь стаканчик с шариком одним нажатием.")
        } catch (t: Throwable) {
            setStatus("Не удалось запустить слежение: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun updateStatus() {
        setStatus(if (Settings.canDrawOverlays(this)) {
            "Разрешение поверх приложений выдано."
        } else {
            "Сначала выдай разрешение поверх других приложений."
        })
    }

    private fun setStatus(value: String) { status?.text = value }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
