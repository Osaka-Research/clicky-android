package com.harvest.clicky

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.harvest.clicky.audio.MicCapture
import com.harvest.clicky.audio.TtsPlayer
import com.harvest.clicky.capture.ScreenCapture
import com.harvest.clicky.model.AppState
import com.harvest.clicky.model.ConversationHistory
import com.harvest.clicky.model.PointTarget
import com.harvest.clicky.model.ScreenshotResult
import com.harvest.clicky.network.AssemblyAiClient
import com.harvest.clicky.network.ClaudeClient
import com.harvest.clicky.network.ElevenLabsClient
import com.harvest.clicky.settings.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Foreground service that owns the full voice interaction loop — the Android
 * equivalent of CompanionManager.cs:
 *   bubble press → mic capture → AssemblyAI transcript → Claude (+ Computer Use) → dot + TTS
 */
class ClickyService : Service() {

    companion object {
        private const val TAG = "ClickyService"
        private const val NOTIF_CHANNEL_ID = "clicky_running"
        private const val NOTIF_ID = 1

        /** Set by MainActivity right before starting this service — MediaProjection
         *  consent can only be obtained from an Activity, so the result is handed off
         *  in-process rather than serialized through the service Intent. */
        var pendingProjectionResultCode: Int = 0
        var pendingProjectionData: Intent? = null
    }

    private val serviceJob = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Default + serviceJob)

    private lateinit var settings: AppSettings
    private lateinit var overlay: OverlayController
    private lateinit var mic: MicCapture
    private lateinit var tts: TtsPlayer
    private lateinit var history: ConversationHistory
    private lateinit var claude: ClaudeClient
    private lateinit var elevenLabs: ElevenLabsClient

    private var mediaProjection: MediaProjection? = null
    private var screenCapture: ScreenCapture? = null

    private var state: AppState = AppState.IDLE
        set(value) {
            field = value
            Log.d(TAG, "State -> $value")
            scope.launch(Dispatchers.Main) { overlay.setBubbleState(value) }
        }

    private var sessionJob: Job? = null
    private var assemblyAi: AssemblyAiClient? = null
    private var transcriptDeferred: CompletableDeferred<String>? = null

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        history = ConversationHistory(maxTurns = 10)
        claude = ClaudeClient(settings, history)
        elevenLabs = ElevenLabsClient(settings)
        mic = MicCapture()
        tts = TtsPlayer()
        overlay = OverlayController(this, onPushToTalkDown = ::onPushToTalkDown, onPushToTalkUp = ::onPushToTalkUp)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundWithNotification()

        val resultCode = pendingProjectionResultCode
        val data = pendingProjectionData
        pendingProjectionData = null

        if (mediaProjection == null && data != null) {
            val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = pm.getMediaProjection(resultCode, data)
            mediaProjection = projection
            val metrics = DisplayMetrics()
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            screenCapture = ScreenCapture(projection, metrics)
        }

        overlay.showBubble()
        return START_STICKY
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(NOTIF_CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_running))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    // ── Push-to-talk lifecycle ──────────────────────────────────────────────

    private fun onPushToTalkDown() {
        if (state == AppState.SPEAKING) {
            Log.d(TAG, "Interrupting TTS")
            tts.stop()
            sessionJob?.cancel()
            state = AppState.IDLE
        }

        if (state != AppState.IDLE) {
            Log.d(TAG, "Pressed but state=$state — ignoring")
            return
        }

        state = AppState.LISTENING
        val transcriptTcs = CompletableDeferred<String>()
        transcriptDeferred = transcriptTcs

        val client = AssemblyAiClient(settings.assemblyAiApiKey)
        assemblyAi = client
        client.onFinalTranscript = { text -> transcriptTcs.complete(text) }
        client.onReceiveLoopEnded = { if (!transcriptTcs.isCompleted) transcriptTcs.complete("") }

        sessionJob = scope.launch {
            try {
                client.connect().await()
                Log.d(TAG, "AssemblyAI connected — streaming mic")
                mic.onChunk = { chunk -> client.sendAudio(chunk) }
                mic.start()
            } catch (e: Exception) {
                Log.e(TAG, "AssemblyAI connect failed: ${e.message}")
                mic.stop()
                state = AppState.IDLE
            }
        }
    }

    private fun onPushToTalkUp() {
        if (state != AppState.LISTENING) return
        state = AppState.PROCESSING

        mic.onChunk = null
        mic.stop()

        val client = assemblyAi
        val transcriptTcs = transcriptDeferred

        sessionJob = scope.launch {
            val screenshots = try {
                screenCapture?.captureAll() ?: emptyList()
            } catch (e: Exception) {
                Log.e(TAG, "Screen capture failed: ${e.message}")
                emptyList<ScreenshotResult>()
            }

            var transcript = ""
            if (client != null && transcriptTcs != null) {
                client.finalizeTurn()
                transcript = awaitTranscript(transcriptTcs, client)
            }

            client?.close()
            assemblyAi = null

            if (transcript.isNotBlank()) {
                processResponse(transcript, screenshots)
            } else {
                Log.d(TAG, "No transcript — back to idle")
                state = AppState.IDLE
            }
        }
    }

    private suspend fun awaitTranscript(tcs: CompletableDeferred<String>, client: AssemblyAiClient): String {
        return try {
            withTimeout(5000) { tcs.await() }
        } catch (e: TimeoutCancellationException) {
            Log.d(TAG, "No transcript after 5s — retrying")
            try {
                client.finalizeTurn()
                withTimeout(3000) { tcs.await() }
            } catch (e2: Exception) {
                Log.e(TAG, "No transcript after 8s total — giving up")
                ""
            }
        } catch (e: Exception) {
            ""
        }
    }

    // ── Claude + TTS ────────────────────────────────────────────────────────

    private suspend fun processResponse(transcript: String, screenshots: List<ScreenshotResult>) {
        val responseBuilder = StringBuilder()
        var detectedTarget: PointTarget? = null
        var isClick = false

        try {
            withContext(Dispatchers.IO) {
                claude.streamResponse(transcript, screenshots).collect { chunk ->
                    responseBuilder.append(chunk)
                    if (detectedTarget == null) {
                        val text = responseBuilder.toString()
                        val clicks = claude.parseClicks(text)
                        val points = claude.parsePoints(text)
                        when {
                            clicks.isNotEmpty() -> { detectedTarget = clicks[0]; isClick = true }
                            points.isNotEmpty() -> { detectedTarget = points[0]; isClick = false }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Claude API error: ${e.message}")
            state = AppState.IDLE
            return
        }

        val target = detectedTarget
        if (target != null && screenshots.isNotEmpty()) {
            var cuSucceeded = false
            try {
                val resized = withContext(Dispatchers.IO) { screenCapture?.captureResizedForComputerUse() }
                if (resized != null) {
                    val primary = screenshots[0]
                    val result = withContext(Dispatchers.IO) {
                        claude.detectElement(resized.base64Jpeg, target.label, primary.width, primary.height)
                    }
                    if (result != null) {
                        val (physX, physY) = result
                        withContext(Dispatchers.Main) { overlay.pointTo(physX, physY, target.label) }
                        if (isClick) performTap(physX, physY)
                        cuSucceeded = true
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Computer Use detection failed: ${e.message}")
            }

            if (!cuSucceeded) {
                withContext(Dispatchers.Main) { overlay.pointTo(target.x, target.y, target.label) }
                if (isClick) performTap(target.x, target.y)
            }
        }

        val fullText = claude.stripPointTags(responseBuilder.toString())
        Log.d(TAG, "Response text: \"$fullText\"")

        if (fullText.isNotBlank()) {
            try {
                val mp3 = withContext(Dispatchers.IO) { elevenLabs.fetchAudio(fullText) }
                tts.play(mp3) { state = AppState.SPEAKING }
            } catch (e: Exception) {
                Log.e(TAG, "TTS failed: ${e.message}")
            }
        }

        state = AppState.IDLE
    }

    /** Sends a real tap via ClickyAccessibilityService, if the user has enabled it. Silent no-op otherwise. */
    private suspend fun performTap(x: Int, y: Int) {
        val service = ClickyAccessibilityService.instance
        if (service == null) {
            Log.d(TAG, "CLICK requested but accessibility service isn't enabled — tap skipped")
            return
        }
        withContext(Dispatchers.Main) {
            val dispatched = service.tapAt(x, y)
            Log.d(TAG, "Tap at ($x,$y) dispatched=$dispatched")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        sessionJob?.cancel()
        mic.stop()
        tts.stop()
        assemblyAi?.close()
        overlay.releaseAll()
        screenCapture?.release()
        mediaProjection?.stop()
        scope.cancel()
        super.onDestroy()
    }
}
