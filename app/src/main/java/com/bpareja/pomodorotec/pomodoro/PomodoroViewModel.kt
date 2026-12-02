package com.bpareja.pomodorotec.pomodoro

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.RingtoneManager
import android.os.CountDownTimer
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.bpareja.pomodorotec.MainActivity
import com.bpareja.pomodorotec.PomodoroReceiver
import com.bpareja.pomodorotec.R
import com.bpareja.pomodorotec.utils.DataSyncManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName

enum class Phase {
    FOCUS, BREAK
}

// ---------------- DURACIONES ----------------
// TEST_MODE = true  -> 10 s de concentración y 5 s de descanso (para grabar pruebas)
// TEST_MODE = false -> 25 min de concentración y 5 min de descanso (normal)
private const val TEST_MODE = false
private val FOCUS_MILLIS = if (TEST_MODE) 10 * 1000L else 25 * 60 * 1000L
private val BREAK_MILLIS = if (TEST_MODE) 5 * 1000L else 5 * 60 * 1000L

// Convierte milisegundos a texto "mm:ss"
private fun formatMillis(millis: Long): String {
    val minutes = (millis / 1000) / 60
    val seconds = (millis / 1000) % 60
    return String.format("%02d:%02d", minutes, seconds)
}

class PomodoroViewModel(application: Application) : AndroidViewModel(application) {
    init {
        instance = this
    }

    // Singleton para acceder al ViewModel desde el BroadcastReceiver
    companion object {
        internal var instance: PomodoroViewModel? = null
        fun skipBreak() {
            instance?.startFocusSession()  // Saltar el descanso y comenzar sesión de concentración
        }
    }

    private val context = getApplication<Application>().applicationContext

    // Estados observables (LiveData)
    private val _timeLeft = MutableLiveData(formatMillis(FOCUS_MILLIS))
    val timeLeft: LiveData<String> = _timeLeft

    private val _isRunning = MutableLiveData(false)
    val isRunning: LiveData<Boolean> = _isRunning

    private val _currentPhase = MutableLiveData(Phase.FOCUS)
    val currentPhase: LiveData<Phase> = _currentPhase

    private val _isSkipBreakButtonVisible = MutableLiveData(false)
    val isSkipBreakButtonVisible: LiveData<Boolean> = _isSkipBreakButtonVisible

    private val _progress = MutableLiveData(0f)
    val progress: LiveData<Float> = _progress

    // Variables de control del timer
    private var countDownTimer: CountDownTimer? = null
    private var totalTimeInMillis: Long = FOCUS_MILLIS
    private var timeRemainingInMillis: Long = FOCUS_MILLIS

    // Cantidad de ciclos (concentración + descanso) completados
    private var completedCycles = 0

    // ----------- FUNCIONES PRINCIPALES ------------

    fun startFocusSession() {
        countDownTimer?.cancel()
        // Si venimos de un descanso (terminado o saltado), se completó un ciclo
        if (_currentPhase.value == Phase.BREAK) {
            completedCycles++
        }
        _currentPhase.value = Phase.FOCUS
        timeRemainingInMillis = FOCUS_MILLIS
        totalTimeInMillis = timeRemainingInMillis
        _timeLeft.value = formatMillis(FOCUS_MILLIS)
        _progress.value = 0f
        _isSkipBreakButtonVisible.value = false
        showNotification()
        startTimer()
    }

    private fun startBreakSession() {
        _currentPhase.value = Phase.BREAK
        timeRemainingInMillis = BREAK_MILLIS
        totalTimeInMillis = timeRemainingInMillis
        _timeLeft.value = formatMillis(BREAK_MILLIS)
        _progress.value = 0f
        _isSkipBreakButtonVisible.value = true
        showNotification()
        startTimer()
    }

    fun startTimer() {
        countDownTimer?.cancel()
        _isRunning.value = true

        countDownTimer = object : CountDownTimer(timeRemainingInMillis, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                timeRemainingInMillis = millisUntilFinished
                _timeLeft.value = formatMillis(millisUntilFinished)
                val progress = 1f - (millisUntilFinished.toFloat() / totalTimeInMillis.toFloat())
                _progress.value = progress

                // ----------- GUARDAR DATOS PARA EL WIDGET -------------
                updateWidgetData()
            }

            override fun onFinish() {
                _isRunning.value = false
                _progress.value = 1f
                when (_currentPhase.value) {
                    Phase.FOCUS -> startBreakSession()
                    Phase.BREAK -> startFocusSession()
                    null -> {}
                }
            }
        }.start()
    }

    fun updateDurations(sessionDuration: Int, breakDuration: Int) {
        DataSyncManager.sendPomodoroData(
            context = getApplication(),
            sessionDuration = sessionDuration,
            breakDuration = breakDuration
        )
    }

    fun updateTimerData() {
        DataSyncManager.sendPomodoroData(
            context = getApplication(),
            sessionDuration = 25,
            breakDuration = 5
        )
    }

    fun pauseTimer() {
        countDownTimer?.cancel()
        _isRunning.value = false
    }

    fun resetTimer() {
        countDownTimer?.cancel()
        _isRunning.value = false
        _currentPhase.value = Phase.FOCUS
        completedCycles = 0
        timeRemainingInMillis = FOCUS_MILLIS
        totalTimeInMillis = timeRemainingInMillis
        _timeLeft.value = formatMillis(FOCUS_MILLIS)
        _progress.value = 0f
        _isSkipBreakButtonVisible.value = false
        updateWidgetData()
    }

    // -------------- ACTUALIZACIÓN DE WIDGET -----------------

    private fun updateWidgetData() {
        val prefs = context.getSharedPreferences("pomodoro_prefs", Context.MODE_PRIVATE)
        prefs.edit().apply {
            putString(
                "phase",
                _currentPhase.value?.let { if (it == Phase.FOCUS) "Concentración" else "Descanso" }
                    ?: "Concentración"
            )
            putString("timeLeft", _timeLeft.value ?: "25:00")
            putInt(
                "progress",
                ((1f - (timeRemainingInMillis.toFloat() / totalTimeInMillis.toFloat())) * 100).toInt()
            )
            apply()
        }
        val intent = Intent(context, com.bpareja.pomodorotec.PomodoroWidgetProvider::class.java)
        intent.action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
        val ids = AppWidgetManager.getInstance(context)
            .getAppWidgetIds(
                ComponentName(context, com.bpareja.pomodorotec.PomodoroWidgetProvider::class.java)
            )
        intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
        context.sendBroadcast(intent)
    }

    // ----------------- NOTIFICACIÓN PERSONALIZADA ------------------------

    private fun showNotification() {
        val phase = _currentPhase.value ?: Phase.FOCUS
        val isFocus = phase == Phase.FOCUS
        val cycleNumber = completedCycles + 1

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE
        )

        val formattedTime = _timeLeft.value ?: formatMillis(FOCUS_MILLIS)

        // Textos distintos según la fase, incluyendo el número de ciclo
        val customTitle = if (isFocus) {
            "🎯 Ciclo $cycleNumber · ¡A concentrarte!"
        } else {
            "☕ ¡Ciclo $cycleNumber terminado! A descansar"
        }
        val customMessage = if (isFocus) {
            "⏰ Restan $formattedTime\n💪 ¡Mantén el enfoque, tú puedes!"
        } else {
            "⏰ Descanso de $formattedTime\n🧘‍♂️ Estira las piernas y toma agua 💧"
        }

        // Imagen grande con título y resumen visibles al expandir la notificación
        val bigImage = BitmapFactory.decodeResource(
            context.resources,
            if (isFocus) R.drawable.focus_image else R.drawable.break_image
        )
        val style = NotificationCompat.BigPictureStyle()
            .bigPicture(bigImage)
            .setBigContentTitle(customTitle)
            .setSummaryText(customMessage.replace("\n", " · "))

        val notificationColor =
            if (isFocus) Color.rgb(178, 34, 34) else Color.rgb(46, 139, 87)

        val vibrationPattern =
            if (isFocus) longArrayOf(0, 100, 100, 100) else longArrayOf(0, 500, 500)

        // Intents para acciones
        val pauseIntent = Intent(context, PomodoroReceiver::class.java).apply { action = "PAUSE_TIMER" }
        val pausePendingIntent = PendingIntent.getBroadcast(
            context, 1, pauseIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val resumeIntent = Intent(context, PomodoroReceiver::class.java).apply { action = "RESUME_TIMER" }
        val resumePendingIntent = PendingIntent.getBroadcast(
            context, 2, resumeIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val skipIntent = Intent(context, PomodoroReceiver::class.java).apply { action = "SKIP_BREAK" }
        val skipPendingIntent = PendingIntent.getBroadcast(
            context, 3, skipIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val endIntent = Intent(context, PomodoroReceiver::class.java).apply { action = "END_TIMER" }
        val endPendingIntent = PendingIntent.getBroadcast(
            context, 4, endIntent, PendingIntent.FLAG_IMMUTABLE
        )

        val progress = ((timeRemainingInMillis * 100) / totalTimeInMillis).toInt()

        val builder = NotificationCompat.Builder(context, MainActivity.CHANNEL_ID)
            .setSmallIcon(
                if (isFocus) R.drawable.baseline_center_focus_strong_24
                else R.drawable.baseline_free_breakfast_24
            )
            .setContentTitle(customTitle)
            .setContentText(customMessage)
            .setStyle(style)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(pendingIntent)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setColor(notificationColor)
            .setColorized(true)
            .setLights(notificationColor, 1000, 1000)
            .setVibrate(vibrationPattern)
            .setProgress(100, progress, false)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))

        // Android muestra como máximo 3 acciones, así que en el descanso
        // se reemplaza "Reanudar" por "Saltar Descanso".
        if (isFocus) {
            builder
                .addAction(R.drawable.baseline_pause_circle_24, "Pausar", pausePendingIntent)
                .addAction(R.drawable.ic_resume, "Reanudar", resumePendingIntent)
                .addAction(R.drawable.ic_stop, "Terminar", endPendingIntent)
        } else {
            builder
                .addAction(R.drawable.ic_skip, "Saltar Descanso", skipPendingIntent)
                .addAction(R.drawable.baseline_pause_circle_24, "Pausar", pausePendingIntent)
                .addAction(R.drawable.ic_stop, "Terminar", endPendingIntent)
        }

        with(NotificationManagerCompat.from(context)) {
            if (ActivityCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                notify(MainActivity.NOTIFICATION_ID, builder.build())
            }
        }
    }
}