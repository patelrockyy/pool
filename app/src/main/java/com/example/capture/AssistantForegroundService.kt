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
import com.example.physics.GameMode
import com.example.physics.PlatoCushionModel
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotSolver
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import com.example.physics.TableScreenBounds
import com.example.vision.AimAlignmentResult
import com.example.vision.BallDetector
import com.example.vision.LastShotAudit
import com.example.vision.MotionPhase
import com.example.vision.MotionPhaseTracker
import com.example.vision.PlatoAimLineDetector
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
        private const val POLL_INTERVAL_MS = 800L
        private const val INITIAL_DELAY_MS = 320L
        private const val CLEAN_CAPTURE_DELAY_MS = 100L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var captureManager: ScreenCaptureManager

    private val tableDetector = TableDetector()
    private val ballDetector = BallDetector()
    private val aimLineDetector = PlatoAimLineDetector()
    private val motionTracker = MotionPhaseTracker()
    private val cushionModel = PlatoCushionModel()
    private val shotSolver = ShotSolver(cushionModel)

    private var guidelineView: GuidelineOverlayView? = null
    private var puckView: TextView? = null
    private var puckParams: WindowManager.LayoutParams? = null
    private var panelView: FloatingPanelView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var isPanelVisible = true
    private var isScanning = false
    private var puckFlashJob: Job? = null

    private var currentSettings = HelperSettings()
    private var currentTableBounds: TableScreenBounds? = null
    private var lastRawTableBounds: TableScreenBounds? = null
    private var detectedBalls: List<DetectedBall> = emptyList()
    private var selectedTargetBallId: Int? = null
    private var requestedPocket: PocketId = PocketId.TOP_RIGHT
    private var currentSolution: ShotSolution? = null
    private var activePathIndex: Int = 0
    private var normalFallbackAvailable = false
    private var currentAlignment: AimAlignmentResult? = null
    private var lastValidPreShotAlignment: AimAlignmentResult? = null
    private var lastValidPreShotLabel: String = "C1"
    private var lastShotAudit: LastShotAudit? = null
    private var consecutiveAlignMisses = 0
    private var alignCheckEnabled = true
    private var motionInProgress = false
    private var captureJob: Job? = null
    private var alignJob: Job? = null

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
                if (!settings.autoDetectTable && motionInProgress) {
                    motionTracker.reset()
                    motionInProgress = false
                }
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
                scope.launch { performScan(forceRescan = true, fromAimButton = true) }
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

    private fun effectivePanelWidthPx(widthDp: Int): Int {
        val screenW = resources.displayMetrics.widthPixels
        val maxAllowed = (screenW - dp(8)).coerceAtLeast(dp(220))
        return dp(widthDp.coerceIn(240, 380)).coerceAtMost(maxAllowed)
    }

    private fun setupOverlayWindows() {
        removeOverlayWindows()
        val type = overlayWindowType()
        val screenW = resources.displayMetrics.widthPixels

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

        // 2. Compact draggable Floating Control Panel docked in the upper non-table header area
        val panel = FloatingPanelView(this, this)
        val pnWidth = effectivePanelWidthPx(currentSettings.floatingPanelWidthDp)
        val pnParams = WindowManager.LayoutParams(
            pnWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screenW - pnWidth) / 2).coerceAtLeast(dp(4))
            // Without FLAG_LAYOUT_IN_SCREEN, y=0 starts right below the status bar
            // keeping the ~99dp strip completely above the Plato Pool table!
            y = dp(2)
        }
        windowManager.addView(panel, pnParams)
        panelView = panel
        panelParams = pnParams
        isPanelVisible = true

        // 3. Compact draggable AIM Puck (46dp x 46dp) parked cleanly outside the left rail
        val puckSize = dp(46)
        val puck = TextView(this).apply {
            text = "AIM"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            gravity = Gravity.CENTER
            contentDescription = "AIM quick scan button"
            background = puckBg(Color.argb(255, 56, 189, 248))
        }
        val pParams = WindowManager.LayoutParams(
            puckSize, puckSize, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(6)
            y = dp(136)
        }
        attachPuckTouch(puck, pParams)
        windowManager.addView(puck, pParams)
        puckView = puck
        puckParams = pParams

        recomputeAndRender()
    }

    private fun puckBg(strokeColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.argb(235, 15, 18, 28))
        setStroke(dp(2), strokeColor)
    }

    private fun flashPuck(label: String, strokeColor: Int, resetAfterMs: Long = 900L) {
        puckFlashJob?.cancel()
        puckView?.apply {
            text = label
            background = puckBg(strokeColor)
        }
        if (resetAfterMs > 0L) {
            puckFlashJob = scope.launch {
                delay(resetAfterMs)
                puckView?.apply {
                    text = "AIM"
                    val baseColor = if (currentTableBounds != null) {
                        Color.argb(255, 34, 197, 94)
                    } else {
                        Color.argb(255, 56, 189, 248)
                    }
                    background = puckBg(baseColor)
                }
            }
        }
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
                        params.x = (startX + dx).coerceIn(0, (resources.displayMetrics.widthPixels - params.width).coerceAtLeast(0))
                        params.y = (startY + dy).coerceIn(0, (resources.displayMetrics.heightPixels - params.height).coerceAtLeast(0))
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPressJob?.cancel()
                    if (!moved && ev.action == MotionEvent.ACTION_UP) {
                        scope.launch { performScan(forceRescan = true, fromAimButton = true) }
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
            // Initial scan hides overlays so MediaProjection sees the pure unobstructed table
            performScan(forceRescan = true, fromAimButton = false)
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                if (currentSettings.autoDetectTable && !isScanning) {
                    performScan(forceRescan = currentTableBounds == null, fromAimButton = false)
                }
            }
        }
        alignJob?.cancel()
        alignJob = scope.launch {
            while (isActive) {
                delay(120L)
                if (alignCheckEnabled && !isScanning && !motionInProgress && currentSettings.showGuidelines) {
                    performAlignmentCheck()
                }
            }
        }
    }

    private suspend fun performAlignmentCheck() {
        val rawBounds = lastRawTableBounds ?: return
        val sol = activeValidSolution() ?: run {
            if (currentAlignment != null) {
                currentAlignment = null
                consecutiveAlignMisses = 0
                renderViewsOnly()
            }
            return
        }
        val firstAimPoint = when (sol.shotType) {
            ShotType.KICK, ShotType.KICK_2B, ShotType.EPIC -> sol.cushionContacts.firstOrNull()?.point ?: sol.ghostBall
            ShotType.NORMAL, ShotType.BANK -> sol.ghostBall
        }
        val aimLabel = if (sol.shotType == ShotType.KICK || sol.shotType == ShotType.KICK_2B || sol.shotType == ShotType.EPIC) "C1" else "GB"
        val screenScaleX = captureManager.realWidthPx.toFloat() / rawBounds.frameWidthPx.coerceAtLeast(1).toFloat()
        val det = withContext(Dispatchers.Default) {
            val frame = captureManager.captureLatestFrame() ?: return@withContext null
            aimLineDetector.detectAndCompare(frame, rawBounds, sol.cueStart, firstAimPoint, screenScaleX)
        }
        if (det != null) {
            consecutiveAlignMisses = 0
            lastValidPreShotAlignment = det
            lastValidPreShotLabel = aimLabel
            val prev = currentAlignment
            // Update only when value meaningfully changed (>= 0.05° or status change) to avoid flicker
            if (prev == null ||
                kotlin.math.abs(det.deltaDeg - prev.deltaDeg) >= 0.05f ||
                kotlin.math.abs(det.lateralErrorPx - prev.lateralErrorPx) >= 0.2f ||
                det.status != prev.status
            ) {
                currentAlignment = det
                renderViewsOnly()
            }
        } else {
            // Debounce transient missed frames so the panel readout stays rock-solid instead of flickering
            consecutiveAlignMisses++
            if (consecutiveAlignMisses >= 6 && currentAlignment != null) {
                currentAlignment = null
                renderViewsOnly()
            }
        }
    }

    private suspend fun performScan(forceRescan: Boolean, fromAimButton: Boolean) {
        if (isScanning) return
        isScanning = true

        val shouldHideOverlays = forceRescan || currentTableBounds == null
        val prevPanelVis = panelView?.visibility ?: View.GONE
        val prevGuideVis = guidelineView?.visibility ?: View.VISIBLE
        val prevPuckVis = puckView?.visibility ?: View.VISIBLE

        if (fromAimButton) {
            motionTracker.reset()
            motionInProgress = false
            flashPuck("...", Color.argb(255, 251, 146, 60), resetAfterMs = 0L)
            if (!currentSettings.showGuidelines) {
                currentSettings = currentSettings.copy(showGuidelines = true)
                settingsRepo.update { it.copy(showGuidelines = true) }
            }
        }

        val prevSelectedBall = detectedBalls.firstOrNull { it.id == selectedTargetBallId }
        var capturedRawBounds: TableScreenBounds? = null
        val result: Triple<TableScreenBounds?, List<DetectedBall>, MotionPhase> = try {
            if (shouldHideOverlays) {
                panelView?.visibility = View.INVISIBLE
                guidelineView?.visibility = View.INVISIBLE
                puckView?.visibility = View.INVISIBLE
                delay(CLEAN_CAPTURE_DELAY_MS)
            }
            withContext(Dispatchers.Default) {
                val frame = captureManager.captureLatestFrame()
                    ?: return@withContext Triple(null, emptyList(), MotionPhase.STATIONARY)
                val rawBounds = tableDetector.detectTable(frame, forceRescan)
                    ?: return@withContext Triple(null, emptyList(), MotionPhase.STATIONARY)
                capturedRawBounds = rawBounds
                val balls = ballDetector.detectBalls(frame, rawBounds, currentSettings.gameMode)
                val scaledBounds = rawBounds.scaleToScreen(captureManager.realWidthPx, captureManager.realHeightPx)
                val phase = if (currentSettings.autoDetectTable && !fromAimButton) {
                    motionTracker.evaluate(balls)
                } else {
                    MotionPhase.STATIONARY
                }
                Triple(scaledBounds, balls, phase)
            }
        } finally {
            if (shouldHideOverlays) {
                panelView?.visibility = if (isPanelVisible) prevPanelVis.takeIf { it == View.VISIBLE } ?: View.VISIBLE else View.GONE
                guidelineView?.visibility = prevGuideVis
                puckView?.visibility = prevPuckVis
            }
            isScanning = false
        }

        val (scaledBounds, balls, phase) = result
        if (scaledBounds == null) {
            if (fromAimButton) {
                currentTableBounds = null
                lastRawTableBounds = null
                detectedBalls = emptyList()
                selectedTargetBallId = null
                currentSolution = null
                currentAlignment = null
                flashPuck("NO", Color.argb(255, 251, 113, 133))
                recomputeAndRender()
            }
            ProjectionTokenHolder.updateStatus(
                LiveServiceStatus(
                    isRunning = true,
                    tableDetected = false,
                    detectedBallCount = 0,
                    motionInProgress = false,
                    statusMessage = "No table detected — open Plato Pool & tap AIM"
                )
            )
            return
        }

        currentTableBounds = scaledBounds
        lastRawTableBounds = capturedRawBounds
        val wasMoving = motionInProgress
        motionInProgress = currentSettings.autoDetectTable && !fromAimButton && (phase == MotionPhase.IN_PROGRESS)
        if (motionInProgress && !wasMoving) {
            // Freeze the exact pre-shot alignment offset the instant the shot begins
            lastValidPreShotAlignment?.let { pre ->
                lastShotAudit = LastShotAudit(
                    deltaDeg = pre.deltaDeg,
                    lateralErrorPx = pre.lateralErrorPx,
                    status = pre.status,
                    targetLabel = lastValidPreShotLabel
                )
            }
        }
        if (motionInProgress) currentAlignment = null

        // Freeze guideline updates during an active shot (unless user tapped AIM explicitly)
        if (phase == MotionPhase.STATIONARY || forceRescan) {
            detectedBalls = balls
            val objectBalls = balls.filter { it.id != 0 }
            if (prevSelectedBall != null) {
                selectedTargetBallId = motionTracker.rematchSelectedTarget(prevSelectedBall, balls)
            }
            // When user taps AIM explicitly (or on clean scan) and there is exactly ONE object ball
            // (e.g. final 8-ball or 9-ball), select it automatically so aiming works immediately!
            if (selectedTargetBallId == null && fromAimButton && objectBalls.size == 1) {
                selectedTargetBallId = objectBalls.first().id
            }
        }

        val hasCue = detectedBalls.any { it.id == 0 }
        val objCount = detectedBalls.count { it.id != 0 }
        if (fromAimButton) {
            if (hasCue && objCount > 0) {
                flashPuck("OK", Color.argb(255, 34, 197, 94))
            } else {
                flashPuck("?", Color.argb(255, 251, 146, 60))
            }
        }

        recomputeAndRender()
        ProjectionTokenHolder.updateStatus(
            LiveServiceStatus(
                isRunning = true,
                tableDetected = true,
                detectedBallCount = objCount,
                motionInProgress = motionInProgress,
                statusMessage = when {
                    motionInProgress -> "Shot in progress"
                    !hasCue -> "Table locked ($objCount balls, cue missing)"
                    else -> "Table locked ($objCount balls)"
                }
            )
        )
    }

    private fun recomputeAndRender() {
        val cue = detectedBalls.firstOrNull { it.id == 0 }
        val target = detectedBalls.firstOrNull { it.id == selectedTargetBallId && it.id != 0 }

        val sol = if (cue != null && target != null) {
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
        currentSolution = sol
        normalFallbackAvailable = if (
            sol is ShotSolution.Impossible &&
            currentSettings.selectedShotType != ShotType.NORMAL &&
            cue != null &&
            target != null
        ) {
            shotSolver.solve(
                cueBall = cue,
                targetBall = target,
                allBalls = detectedBalls,
                requestedPocket = requestedPocket,
                shotType = ShotType.NORMAL,
                spinPreset = currentSettings.selectedSpin
            ) is ShotSolution.Valid
        } else {
            false
        }

        if (currentSolution !is ShotSolution.Valid) {
            activePathIndex = 0
            currentAlignment = null
            lastValidPreShotAlignment = null
        } else {
            val total = 1 + (currentSolution as ShotSolution.Valid).alternatePaths.size
            if (activePathIndex >= total) activePathIndex = 0
        }
        renderViewsOnly()
    }

    private fun activeValidSolution(): ShotSolution.Valid? {
        val base = currentSolution as? ShotSolution.Valid ?: return null
        if (activePathIndex <= 0 || base.alternatePaths.isEmpty()) return base
        val idx = activePathIndex % (1 + base.alternatePaths.size)
        return if (idx == 0) base else base.alternatePaths[idx - 1]
    }

    private fun renderViewsOnly() {
        val baseSol = currentSolution
        val displaySol: ShotSolution? = if (baseSol is ShotSolution.Valid) {
            activeValidSolution()
        } else {
            baseSol
        }
        val totalPaths = if (baseSol is ShotSolution.Valid) 1 + baseSol.alternatePaths.size else 1

        guidelineView?.let { gv ->
            gv.tableBounds = currentTableBounds
            gv.detectedBalls = detectedBalls
            gv.selectedTargetBallId = selectedTargetBallId
            gv.requestedPocket = requestedPocket
            gv.solution = displaySol
            gv.alignmentResult = if (alignCheckEnabled) currentAlignment else null
            gv.lastShotAudit = if (alignCheckEnabled) lastShotAudit else null
            gv.showGuidelines = currentSettings.showGuidelines
            gv.extendedGuidelines = currentSettings.extendedGuidelines
            gv.showBallIds = currentSettings.showBallIds
            gv.showPocketRings = currentSettings.showPocketRings
            gv.overlayOpacity = currentSettings.overlayOpacity
        }

        panelView?.render(
            settings = currentSettings,
            tableDetected = currentTableBounds != null,
            balls = detectedBalls,
            selectedTargetBallId = selectedTargetBallId,
            requestedPocket = requestedPocket,
            solution = displaySol,
            motionInProgress = motionInProgress,
            alignmentResult = if (alignCheckEnabled) currentAlignment else null,
            alignCheckEnabled = alignCheckEnabled,
            normalFallbackAvailable = normalFallbackAvailable,
            pathIndex = activePathIndex,
            totalPaths = totalPaths,
            lastShotAudit = if (alignCheckEnabled) lastShotAudit else null
        )
    }

    private fun setPanelVisible(visible: Boolean) {
        isPanelVisible = visible
        panelView?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun applyPanelWidth(widthDp: Int) {
        val pv = panelView ?: return
        val params = panelParams ?: return
        val px = effectivePanelWidthPx(widthDp)
        if (params.width != px) {
            params.width = px
            val screenW = resources.displayMetrics.widthPixels
            params.x = params.x.coerceIn(0, (screenW - px).coerceAtLeast(0))
            runCatching { windowManager.updateViewLayout(pv, params) }
        }
    }

    private fun removeOverlayWindows() {
        puckFlashJob?.cancel()
        listOf(panelView, puckView, guidelineView).forEach { v ->
            if (v != null) runCatching { windowManager.removeView(v) }
        }
        panelView = null; panelParams = null
        puckView = null; puckParams = null
        guidelineView = null
    }

    private fun stopHelper() {
        captureJob?.cancel()
        alignJob?.cancel()
        captureManager.stop()
        removeOverlayWindows()
        ProjectionTokenHolder.updateStatus(LiveServiceStatus(isRunning = false, statusMessage = "Stopped"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        captureJob?.cancel()
        alignJob?.cancel()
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
        val maxX = (resources.displayMetrics.widthPixels - params.width).coerceAtLeast(0)
        val maxY = (resources.displayMetrics.heightPixels - dp(60)).coerceAtLeast(0)
        params.x = (params.x + dxPx).coerceIn(0, maxX)
        params.y = (params.y + dyPx).coerceIn(0, maxY)
        runCatching { windowManager.updateViewLayout(pv, params) }
    }

    override fun onScanClicked() {
        scope.launch { performScan(forceRescan = true, fromAimButton = true) }
    }

    override fun onMinimizeClicked() = setPanelVisible(false)
    override fun onStopClicked() = stopHelper()

    override fun onTargetBallSelected(ballId: Int) {
        selectedTargetBallId = ballId
        activePathIndex = 0
        recomputeAndRender()
    }

    override fun onPocketSelected(pocket: PocketId) {
        requestedPocket = pocket
        activePathIndex = 0
        recomputeAndRender()
    }

    override fun onShotTypeSelected(shotType: ShotType) {
        activePathIndex = 0
        scope.launch { settingsRepo.update { it.copy(selectedShotType = shotType) } }
    }

    override fun onSpinSelected(spin: SpinPreset) {
        activePathIndex = 0
        scope.launch { settingsRepo.update { it.copy(selectedSpin = spin) } }
    }

    override fun onToggleGuidelines() {
        scope.launch { settingsRepo.update { it.copy(showGuidelines = !it.showGuidelines) } }
    }

    override fun onToggleAutoDetect() {
        scope.launch { settingsRepo.update { it.copy(autoDetectTable = !it.autoDetectTable) } }
    }

    override fun onToggleAlignCheck() {
        alignCheckEnabled = !alignCheckEnabled
        if (!alignCheckEnabled) currentAlignment = null
        renderViewsOnly()
    }

    override fun onToggleGameMode() {
        scope.launch {
            val next = if (currentSettings.gameMode == GameMode.EIGHT_BALL) GameMode.NINE_BALL else GameMode.EIGHT_BALL
            settingsRepo.update { it.copy(gameMode = next) }
        }
    }

    override fun onResizeDelta(deltaDp: Int) {
        scope.launch {
            settingsRepo.update { it.copy(floatingPanelWidthDp = (it.floatingPanelWidthDp + deltaDp).coerceIn(240, 380)) }
        }
    }

    override fun onOpacityChanged(opacity: Float) {
        scope.launch { settingsRepo.update { it.copy(overlayOpacity = opacity.coerceIn(0.35f, 1.0f)) } }
    }

    override fun onCyclePathClicked() {
        val base = currentSolution as? ShotSolution.Valid ?: return
        val total = 1 + base.alternatePaths.size
        if (total <= 1) return
        activePathIndex = (activePathIndex + 1) % total
        currentAlignment = null
        renderViewsOnly()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
