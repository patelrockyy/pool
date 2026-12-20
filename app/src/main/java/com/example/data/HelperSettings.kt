package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.physics.GameMode
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.helperDataStore: DataStore<Preferences> by preferencesDataStore(name = "plato_pool_helper_settings")

data class HelperSettings(
    val gameMode: GameMode = GameMode.EIGHT_BALL,
    val selectedShotType: ShotType = ShotType.NORMAL,
    val selectedSpin: SpinPreset = SpinPreset.SPIN_NONE,
    val autoDetectTable: Boolean = true,
    val showGuidelines: Boolean = true,
    val extendedGuidelines: Boolean = true,
    val showBallIds: Boolean = true,
    val showPocketRings: Boolean = true,
    val overlayOpacity: Float = 0.90f,
    val floatingPanelWidthDp: Int = 278,
    val cushionAngleLossScale: Float = 1.00f,
    val sidespinScale: Float = 1.00f
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val GAME_MODE = stringPreferencesKey("game_mode")
        val SHOT_TYPE = stringPreferencesKey("shot_type")
        val SPIN_PRESET = stringPreferencesKey("spin_preset")
        val AUTO_DETECT = booleanPreferencesKey("auto_detect_table")
        val SHOW_GUIDELINES = booleanPreferencesKey("show_guidelines")
        val EXTENDED_GUIDELINES = booleanPreferencesKey("extended_guidelines")
        val SHOW_BALL_IDS = booleanPreferencesKey("show_ball_ids")
        val SHOW_POCKET_RINGS = booleanPreferencesKey("show_pocket_rings")
        val OVERLAY_OPACITY = floatPreferencesKey("overlay_opacity")
        val PANEL_WIDTH_DP = intPreferencesKey("floating_panel_width_dp")
        val CUSHION_LOSS_SCALE = floatPreferencesKey("cushion_angle_loss_scale")
        val SIDESPIN_SCALE = floatPreferencesKey("sidespin_scale")
    }

    val settingsFlow: Flow<HelperSettings> = context.helperDataStore.data.map { prefs ->
        HelperSettings(
            gameMode = runCatching { GameMode.valueOf(prefs[Keys.GAME_MODE] ?: GameMode.EIGHT_BALL.name) }
                .getOrDefault(GameMode.EIGHT_BALL),
            selectedShotType = runCatching { ShotType.valueOf(prefs[Keys.SHOT_TYPE] ?: ShotType.NORMAL.name) }
                .getOrDefault(ShotType.NORMAL),
            selectedSpin = runCatching { SpinPreset.valueOf(prefs[Keys.SPIN_PRESET] ?: SpinPreset.SPIN_NONE.name) }
                .getOrDefault(SpinPreset.SPIN_NONE),
            autoDetectTable = prefs[Keys.AUTO_DETECT] ?: true,
            showGuidelines = prefs[Keys.SHOW_GUIDELINES] ?: true,
            extendedGuidelines = prefs[Keys.EXTENDED_GUIDELINES] ?: true,
            showBallIds = prefs[Keys.SHOW_BALL_IDS] ?: true,
            showPocketRings = prefs[Keys.SHOW_POCKET_RINGS] ?: true,
            overlayOpacity = (prefs[Keys.OVERLAY_OPACITY] ?: 0.90f).coerceIn(0.35f, 1.00f),
            floatingPanelWidthDp = (prefs[Keys.PANEL_WIDTH_DP] ?: 278).coerceIn(228, 360),
            cushionAngleLossScale = (prefs[Keys.CUSHION_LOSS_SCALE] ?: 1.00f).coerceIn(0.50f, 1.50f),
            sidespinScale = (prefs[Keys.SIDESPIN_SCALE] ?: 1.00f).coerceIn(0.50f, 1.50f)
        )
    }

    suspend fun update(transform: (HelperSettings) -> HelperSettings) {
        context.helperDataStore.edit { prefs ->
            val current = HelperSettings(
                gameMode = runCatching { GameMode.valueOf(prefs[Keys.GAME_MODE] ?: GameMode.EIGHT_BALL.name) }
                    .getOrDefault(GameMode.EIGHT_BALL),
                selectedShotType = runCatching { ShotType.valueOf(prefs[Keys.SHOT_TYPE] ?: ShotType.NORMAL.name) }
                    .getOrDefault(ShotType.NORMAL),
                selectedSpin = runCatching { SpinPreset.valueOf(prefs[Keys.SPIN_PRESET] ?: SpinPreset.SPIN_NONE.name) }
                    .getOrDefault(SpinPreset.SPIN_NONE),
                autoDetectTable = prefs[Keys.AUTO_DETECT] ?: true,
                showGuidelines = prefs[Keys.SHOW_GUIDELINES] ?: true,
                extendedGuidelines = prefs[Keys.EXTENDED_GUIDELINES] ?: true,
                showBallIds = prefs[Keys.SHOW_BALL_IDS] ?: true,
                showPocketRings = prefs[Keys.SHOW_POCKET_RINGS] ?: true,
                overlayOpacity = (prefs[Keys.OVERLAY_OPACITY] ?: 0.90f).coerceIn(0.35f, 1.00f),
                floatingPanelWidthDp = (prefs[Keys.PANEL_WIDTH_DP] ?: 278).coerceIn(228, 360),
                cushionAngleLossScale = (prefs[Keys.CUSHION_LOSS_SCALE] ?: 1.00f).coerceIn(0.50f, 1.50f),
                sidespinScale = (prefs[Keys.SIDESPIN_SCALE] ?: 1.00f).coerceIn(0.50f, 1.50f)
            )
            val next = transform(current)
            prefs[Keys.GAME_MODE] = next.gameMode.name
            prefs[Keys.SHOT_TYPE] = next.selectedShotType.name
            prefs[Keys.SPIN_PRESET] = next.selectedSpin.name
            prefs[Keys.AUTO_DETECT] = next.autoDetectTable
            prefs[Keys.SHOW_GUIDELINES] = next.showGuidelines
            prefs[Keys.EXTENDED_GUIDELINES] = next.extendedGuidelines
            prefs[Keys.SHOW_BALL_IDS] = next.showBallIds
            prefs[Keys.SHOW_POCKET_RINGS] = next.showPocketRings
            prefs[Keys.OVERLAY_OPACITY] = next.overlayOpacity.coerceIn(0.35f, 1.00f)
            prefs[Keys.PANEL_WIDTH_DP] = next.floatingPanelWidthDp.coerceIn(228, 360)
            prefs[Keys.CUSHION_LOSS_SCALE] = next.cushionAngleLossScale.coerceIn(0.50f, 1.50f)
            prefs[Keys.SIDESPIN_SCALE] = next.sidespinScale.coerceIn(0.50f, 1.50f)
        }
    }
}
