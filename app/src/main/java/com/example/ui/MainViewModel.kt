package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.capture.LiveServiceStatus
import com.example.capture.ProjectionTokenHolder
import com.example.data.HelperSettings
import com.example.data.SettingsRepository
import com.example.physics.BallGroup
import com.example.physics.CushionTuning
import com.example.physics.DetectedBall
import com.example.physics.PlatoCushionModel
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotSolver
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import com.example.physics.TableGeometry
import com.example.physics.Vec2
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SandboxState(
    val cueBall: DetectedBall = DetectedBall(0, Vec2(0.32f, 1.38f), group = BallGroup.CUE, colorArgb = 0xFFF8FAFC.toInt()),
    val targetBall: DetectedBall = DetectedBall(9, Vec2(0.74f, 0.62f), group = BallGroup.STRIPE, colorArgb = 0xFFFACC15.toInt()),
    val blockerBall: DetectedBall = DetectedBall(3, Vec2(0.55f, 0.96f), group = BallGroup.SOLID, colorArgb = 0xFFEF4444.toInt()),
    val includeBlocker: Boolean = false,
    val selectedPocket: PocketId = PocketId.TOP_RIGHT,
    val shotType: ShotType = ShotType.NORMAL,
    val spinPreset: SpinPreset = SpinPreset.SPIN_NONE,
    val solution: ShotSolution? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsRepo = SettingsRepository(application)
    private val cushionModel = PlatoCushionModel()
    private val shotSolver = ShotSolver(cushionModel)

    val settings: StateFlow<HelperSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, HelperSettings())

    val serviceStatus: StateFlow<LiveServiceStatus> = ProjectionTokenHolder.serviceStatus

    private val _sandbox = MutableStateFlow(SandboxState())
    val sandbox: StateFlow<SandboxState> = _sandbox

    init {
        viewModelScope.launch {
            settings.collect { s ->
                cushionModel.tuning = CushionTuning(
                    cushionAngleLossScale = s.cushionAngleLossScale,
                    sidespinScale = s.sidespinScale
                )
                solveSandbox()
            }
        }
        solveSandbox()
    }

    fun updateSettings(transform: (HelperSettings) -> HelperSettings) {
        viewModelScope.launch { settingsRepo.update(transform) }
    }

    fun setSandboxShotType(type: ShotType) {
        _sandbox.value = _sandbox.value.copy(shotType = type)
        solveSandbox()
    }

    fun setSandboxPocket(pocket: PocketId) {
        _sandbox.value = _sandbox.value.copy(selectedPocket = pocket)
        solveSandbox()
    }

    fun setSandboxSpin(spin: SpinPreset) {
        _sandbox.value = _sandbox.value.copy(spinPreset = spin)
        solveSandbox()
    }

    fun toggleSandboxBlocker() {
        _sandbox.value = _sandbox.value.copy(includeBlocker = !_sandbox.value.includeBlocker)
        solveSandbox()
    }

    fun moveSandboxCue(pos: Vec2) {
        val clamped = TableGeometry.clampBallCenter(pos)
        _sandbox.value = _sandbox.value.copy(cueBall = _sandbox.value.cueBall.copy(position = clamped))
        solveSandbox()
    }

    fun moveSandboxTarget(pos: Vec2) {
        val clamped = TableGeometry.clampBallCenter(pos)
        _sandbox.value = _sandbox.value.copy(targetBall = _sandbox.value.targetBall.copy(position = clamped))
        solveSandbox()
    }

    fun moveSandboxBlocker(pos: Vec2) {
        val clamped = TableGeometry.clampBallCenter(pos)
        _sandbox.value = _sandbox.value.copy(blockerBall = _sandbox.value.blockerBall.copy(position = clamped))
        solveSandbox()
    }

    private fun solveSandbox() {
        val st = _sandbox.value
        val all = buildList {
            add(st.cueBall)
            add(st.targetBall)
            if (st.includeBlocker) add(st.blockerBall)
        }
        val sol = shotSolver.solve(
            cueBall = st.cueBall,
            targetBall = st.targetBall,
            allBalls = all,
            requestedPocket = st.selectedPocket,
            shotType = st.shotType,
            spinPreset = st.spinPreset
        )
        _sandbox.value = st.copy(solution = sol)
    }
}
