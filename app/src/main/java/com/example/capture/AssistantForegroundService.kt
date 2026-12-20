package com.example.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.HelperSettings
import com.example.data.SettingsRepository
import com.example.overlay.FloatingPanelCallbacks
import com.example.overlay.FloatingPanelView
import com.example.overlay.GuidelineOverlayView
import com.example.physics.CushionTuning
import com.example.physics.DetectedBall
import com.example.physics.PlatoCushionModel
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotSolver
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import com.example.physics.TableScreenBounds
import com.example.vision.BallDetector
import com.example.vision.MotionPhase
import com.example.vision.MotionPhaseTracker
import com.example.vision.TableDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class AssistantForegroundService : Service(), FloatingPanelCallbacks {

    companion object {
        const val ACTION_START = "com.example.action.START_HELPER"
        const val ACTION_STOP = "com.example.action.STOP_HELPER"
        const val ACTION_SCAN = "com.example.action.SCAN_TABLE"
        const val ACTION_TOGGLE_PANEL = "com.example.action.TOGGLE_PANEL"
        private const val CHANNEL_ID = "plato_pool_helper_live"
        private const val NOTIFICATION_ID = 2042
        private const val POLL_INTERVAL_MS = 750L
        private const val INITIAL_DELAY_MS = 300L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var captureManager: ScreenCaptureManager

    private val tableDetector = TableDetector()
    private val ballDetector = BallDetector()
    private val motionTracker = MotionPhaseTracker()
    private val cushionModel = PlatoCushionModel()
    private val shotSolver = ShotSolver(cushionModel)

    private var guidelineView: GuidelineOverlayView? = null
    private var puckView: TextView? = null
    private var puckParams: WindowManager.LayoutParams? = null
    private var panelView: FloatingPanelView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var isPanelVisible = true

    private var currentSettings = HelperSettings()
    private var currentTableBounds: TableScreenBounds? = null
    private var detectedBalls: List<DetectedBall> = emptyList()
    private var selectedTargetBallId: Int? = null
    private var requestedPocket: PocketId = PocketId.TOP_RIGHT
    private var currentSolution: ShotSolution? = null
    private var motionInProgress = false
    private var captureJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        settingsRepo = SettingsRepository(this)
        captureManager = ScreenCaptureManager(this)
        createNotificationChannel()

        scope.launch {
            settingsRepo.settingsFlow.collectLatest { settings ->
                currentSettings = settings
                cushionModel.tuning = CushionTuning(
                    cushionAngleLossScale = settings.cushionAngleLossScale,
                    sidespinScale = settings.sidespinScale
                )
                applyPanelWidth(settings.floatingPanelWidthDp)
                recomputeAndRender()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopHelper()
                return START_NOT_STICKY
            }
            ACTION_SCAN -> {
                scope.launch { performScan(forceRescan = true) }
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PANEL -> {
                setPanelVisible(!isPanelVisible)
                return START_NOT_STICKY
            }
        }

        startAsForeground()
        val token = ProjectionTokenHolder.consumeProjectionResult()
        if (token == null) {
            ProjectionTokenHolder.updateStatus(
                LiveServiceStatus(isRunning = false, statusMessage = "Screen capture permission missing")
            )
            stopSelf()
            return START_NOT_STICKY
        }

        val started = captureManager.start(token.first, token.second) {
            scope.launch { stopHelper() }
        }
        if (!started) {
            ProjectionTokenHolder.updateStatus(
                LiveServiceStatus(isRunning = false, statusMessage = "Failed to start MediaProjection")
            )
            stopSelf()
            return START_NOT_STICKY
        }

        setupOverlayWindows()
        startCaptureLoop()
        ProjectionTokenHolder.updateStatus(
            LiveServiceStatus(isRunning = true, statusMessage = "Scanning live table…")
        )
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val scanIntent = PendingIntent.getService(
            this, 1, Intent(this, AssistantForegroundService::class.java).setAction(ACTION_SCAN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val panelIntent = PendingIntent.getService(
            this, 2, Intent(this, AssistantForegroundService::class.java).setAction(ACTION_TOGGLE_PANEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 3, Intent(this, AssistantForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.action_scan_table), scanIntent)
            .addAction(0, getString(R.string.action_show_panel), panelIntent)
            .addAction(0, getString(R.string.action_stop_helper), stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun setupOverlayWindows() {
        removeOverlayWindows()
        val type = overlayWindowType()

        // 1. Fullscreen passthrough Guideline Canvas
        val guideView = GuidelineOverlayView(this)
        val guideParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        windowManager.addView(guideView, guideParams)
        guidelineView = guideView

        // 2. Draggable AIM Puck (52dp x 52dp) — Tap = scan, Long-press = toggle panel
        val puckSize = dp(52)
        val puck = TextView(this).apply {
            text = "AIM"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = "AIM quick scan puck"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(235, 11, 27, 24))
                setStroke(dp(2), Color.argb(255, 56, 189, 248))
            }
        }
        val pParams = WindowManager.LayoutParams(
            puckSize, puckSize, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(140)
        }
        attachPuckTouch(puck, pParams)
        windowManager.addView(puck, pParams)
        puckView = puck
        puckParams = pParams

        // 3. Draggable Floating Control Panel
        val panel = FloatingPanelView(this, this)
        val pnParams = WindowManager.LayoutParams(
            dp(currentSettings.floatingPanelWidthDp),
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(210)
        }
        windowManager.addView(panel, pnParams)
        panelView = panel
        panelParams = pnParams
        isPanelVisible = true
        recomputeAndRender()
    }

    private fun attachPuckTouch(view: View, params: WindowManager.LayoutParams) {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longPressJob: Job? = null

        view.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    longPressJob = scope.launch {
                        delay(450L)
                        if (!moved) {
                            setPanelVisible(!isPanelVisible)
                            moved = true
                        }
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        longPressJob?.cancel()
                        params.x = startX + dx
                        params.y = startY + dy
                        windowManager.updateViewLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPressJob?.cancel()
                    if (!moved && ev.action == MotionEvent.ACTION_UP) {
                        scope.launch { performScan(forceRescan = true) }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun startCaptureLoop() {
        captureJob?.cancel()
        captureJob = scope.launch {
            delay(INITIAL_DELAY_MS)
            while (isActive) {
                if (currentSettings.autoDetectTable) {
                    performScan(forceRescan = false)
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun performScan(forceRescan: Boolean) {
        val prevSelectedBall = detectedBalls.firstOrNull { it.id == selectedTargetBallId }
        val result = withContext(Dispatchers.Default) {
            val frame = captureManager.captureLatestFrame() ?: return@withContext null
            val rawBounds = tableDetector.detectTable(frame, forceRescan) ?: return@withContext null
            val balls = ballDetector.detectBalls(frame, rawBounds, currentSettings.gameMode)
            val scaledBounds = rawBounds.scaleToScreen(captureManager.realWidthPx, captureManager.realHeightPx)
            Triple(scaledBounds, balls, motionTracker.evaluate(balls))
        } ?: return

        val (scaledBounds, balls, phase) = result
        currentTableBounds = scaledBounds
        motionInProgress = (phase == MotionPhase.IN_PROGRESS)

        // Freeze guideline updates during an active shot!
        if (phase == MotionPhase.STATIONARY || forceRescan) {
            detectedBalls = balls
            // NEVER auto-select a target ball; only rematch if user already picked one
            if (prevSelectedBall != null) {
                selectedTargetBallId = motionTracker.rematchSelectedTarget(prevSelectedBall, balls)
            }
        }

        recomputeAndRender()
        ProjectionTokenHolder.updateStatus(
            LiveServiceStatus(
                isRunning = true,
                tableDetected = true,
                detectedBallCount = detectedBalls.count { it.id != 0 },
                motionInProgress = motionInProgress,
                statusMessage = if (motionInProgress) "Shot in progress" else "Table locked (${detectedBalls.count { it.id != 0 }} balls)"
            )
        )
    }

    private fun recomputeAndRender() {
        val cue = detectedBalls.firstOrNull { it.id == 0 }
        val target = detectedBalls.firstOrNull { it.id == selectedTargetBallId && it.id != 0 }

        currentSolution = if (cue != null && target != null) {
            shotSolver.solve(
                cueBall = cue,
                targetBall = target,
                allBalls = detectedBalls,
                requestedPocket = requestedPocket,
                shotType = currentSettings.selectedShotType,
                spinPreset = currentSettings.selectedSpin
            )
        } else {
            null
        }

        guidelineView?.let { gv ->
            gv.tableBounds = currentTableBounds
            gv.detectedBalls = detectedBalls
            gv.selectedTargetBallId = selectedTargetBallId
            gv.requestedPocket = requestedPocket
            gv.solution = currentSolution
            gv.showGuidelines = currentSettings.showGuidelines
            gv.extendedGuidelines = currentSettings.extendedGuidelines
            gv.showBallIds = currentSettings.showBallIds
            gv.showPocketRings = currentSettings.showPocketRings
            gv.overlayOpacity = currentSettings.overlayOpacity
        }

        panelView?.render(
            settings = currentSettings,
            balls = detectedBalls,
            selectedTargetBallId = selectedTargetBallId,
            requestedPocket = requestedPocket,
            solution = currentSolution,
            motionInProgress = motionInProgress
        )
    }

    private fun setPanelVisible(visible: Boolean) {
        isPanelVisible = visible
        panelView?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun applyPanelWidth(widthDp: Int) {
        val pv = panelView ?: return
        val params = panelParams ?: return
        val px = dp(widthDp.coerceIn(228, 360))
        if (params.width != px) {
            params.width = px
            runCatching { windowManager.updateViewLayout(pv, params) }
        }
    }

    private fun removeOverlayWindows() {
        listOf(panelView, puckView, guidelineView).forEach { v ->
            if (v != null) runCatching { windowManager.removeView(v) }
        }
        panelView = null; panelParams = null
        puckView = null; puckParams = null
        guidelineView = null
    }

    private fun stopHelper() {
        captureJob?.cancel()
        captureManager.stop()
        removeOverlayWindows()
        ProjectionTokenHolder.updateStatus(LiveServiceStatus(isRunning = false, statusMessage = "Stopped"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        captureJob?.cancel()
        captureManager.stop()
        removeOverlayWindows()
        scope.cancel()
        ProjectionTokenHolder.updateStatus(LiveServiceStatus(isRunning = false, statusMessage = "Stopped"))
        super.onDestroy()
    }

    // ---- FloatingPanelCallbacks ----
    override fun onDragBy(dxPx: Int, dyPx: Int) {
        val pv = panelView ?: return
        val params = panelParams ?: return
        params.x += dxPx
        params.y += dyPx
        runCatching { windowManager.updateViewLayout(pv, params) }
    }

    override fun onScanClicked() {
        scope.launch { performScan(forceRescan = true) }
    }

    override fun onMinimizeClicked() = setPanelVisible(false)
    override fun onStopClicked() = stopHelper()

    override fun onTargetBallSelected(ballId: Int) {
        selectedTargetBallId = ballId
        recomputeAndRender()
    }

    override fun onPocketSelected(pocket: PocketId) {
        requestedPocket = pocket
        recomputeAndRender()
    }

    override fun onShotTypeSelected(shotType: ShotType) {
        scope.launch { settingsRepo.update { it.copy(selectedShotType = shotType) } }
    }

    override fun onSpinSelected(spin: SpinPreset) {
        scope.launch { settingsRepo.update { it.copy(selectedSpin = spin) } }
    }

    override fun onToggleGuidelines() {
        scope.launch { settingsRepo.update { it.copy(showGuidelines = !it.showGuidelines) } }
    }

    override fun onToggleAutoDetect() {
        scope.launch { settingsRepo.update { it.copy(autoDetectTable = !it.autoDetectTable) } }
    }

    override fun onResizeDelta(deltaDp: Int) {
        scope.launch {
            settingsRepo.update { it.copy(floatingPanelWidthDp = (it.floatingPanelWidthDp + deltaDp).coerceIn(228, 360)) }
        }
    }

    override fun onOpacityChanged(opacity: Float) {
        scope.launch { settingsRepo.update { it.copy(overlayOpacity = opacity.coerceIn(0.35f, 1.0f)) } }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
