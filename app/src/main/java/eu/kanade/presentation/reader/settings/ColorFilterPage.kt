package eu.kanade.presentation.reader.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.alpha
import androidx.core.graphics.blue
import androidx.core.graphics.green
import androidx.core.graphics.red
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.Companion.ColorFilterMode
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.util.mediatek.MediaTekNpu
import eu.kanade.tachiyomi.util.waifu2x.GarasuUpscaler
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.HeadingItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
internal fun ColorFilterPage(screenModel: ReaderSettingsScreenModel) {
    val customBrightness by screenModel.preferences.customBrightness.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_custom_brightness),
        pref = screenModel.preferences.customBrightness,
    )

    /*
     * Sets the brightness of the screen. Range is [-75, 100].
     * From -75 to -1 a semi-transparent black view is shown at the top with the minimum brightness.
     * From 1 to 100 it sets that value as brightness.
     * 0 sets system brightness and hides the overlay.
     */
    if (customBrightness) {
        val customBrightnessValue by screenModel.preferences.customBrightnessValue.collectAsState()
        SliderItem(
            value = customBrightnessValue,
            valueRange = -75..100,
            steps = 0,
            label = stringResource(MR.strings.pref_custom_brightness),
            onChange = { screenModel.preferences.customBrightnessValue.set(it) },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }

    val colorFilter by screenModel.preferences.colorFilter.collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_custom_color_filter),
        pref = screenModel.preferences.colorFilter,
    )
    if (colorFilter) {
        val colorFilterValue by screenModel.preferences.colorFilterValue.collectAsState()
        SliderItem(
            value = colorFilterValue.red,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_r_value),
            onChange = { newRValue ->
                screenModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newRValue, RED_MASK, 16)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        SliderItem(
            value = colorFilterValue.green,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_g_value),
            onChange = { newGValue ->
                screenModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newGValue, GREEN_MASK, 8)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        SliderItem(
            value = colorFilterValue.blue,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_b_value),
            onChange = { newBValue ->
                screenModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newBValue, BLUE_MASK, 0)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        SliderItem(
            value = colorFilterValue.alpha,
            valueRange = 0..255,
            steps = 0,
            label = stringResource(MR.strings.color_filter_a_value),
            onChange = { newAValue ->
                screenModel.preferences.colorFilterValue.getAndSet {
                    getColorValue(it, newAValue, ALPHA_MASK, 24)
                }
            },
            pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )

        val colorFilterMode by screenModel.preferences.colorFilterMode.collectAsState()
        SettingsChipRow(MR.strings.pref_color_filter_mode) {
            ColorFilterMode.mapIndexed { index, it ->
                FilterChip(
                    selected = colorFilterMode == index,
                    onClick = { screenModel.preferences.colorFilterMode.set(index) },
                    label = { Text(stringResource(it.first)) },
                )
            }
        }
    }

    CheckboxItem(
        label = stringResource(MR.strings.pref_grayscale),
        pref = screenModel.preferences.grayscale,
    )
    CheckboxItem(
        label = stringResource(MR.strings.pref_inverted_colors),
        pref = screenModel.preferences.invertedColors,
    )

    // KMK -->
    GarasuUpscaleSettings(screenModel)
    // KMK <--
}

// KMK -->
@Composable
private fun GarasuUpscaleSettings(screenModel: ReaderSettingsScreenModel) {
    HeadingItem(stringResource(KMR.strings.garasu_upscale_heading))
    if (!GarasuUpscaler.isSupported) {
        Text(
            text = stringResource(KMR.strings.garasu_upscale_unsupported),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        return
    }
    val enabled by screenModel.preferences.garasuUpscale.collectAsState()
    CheckboxItem(
        label = stringResource(KMR.strings.garasu_upscale),
        pref = screenModel.preferences.garasuUpscale,
    )
    if (enabled) {
        val model by screenModel.preferences.garasuUpscaleModel.collectAsState()
        SettingsChipRow(KMR.strings.garasu_upscale_model) {
            listOf(
                GarasuUpscaler.MODEL_REAL_CUGAN to KMR.strings.garasu_upscale_model_real_cugan,
                GarasuUpscaler.MODEL_ANIME4K to KMR.strings.garasu_upscale_model_anime4k,
            ).forEach { (value, label) ->
                FilterChip(
                    selected = model == value,
                    onClick = { screenModel.preferences.garasuUpscaleModel.set(value) },
                    label = { Text(stringResource(label)) },
                )
            }
        }
        if (model == GarasuUpscaler.MODEL_REAL_CUGAN && MediaTekNpu.isDeviceSupported()) {
            GarasuProcessorSettings(screenModel)
        }
        CheckboxItem(
            label = stringResource(KMR.strings.garasu_upscale_keep_colors),
            pref = screenModel.preferences.garasuUpscaleKeepColors,
        )
        Text(
            text = stringResource(KMR.strings.garasu_upscale_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
    }
}

/** GPU or MediaTek NPU (experimental), and why the NPU couldn't be used, with a retry. */
@Composable
private fun GarasuProcessorSettings(screenModel: ReaderSettingsScreenModel) {
    val context = LocalContext.current
    val hasModel = remember { MediaTekNpu.hasModel(context) }
    val processor by screenModel.preferences.garasuUpscaleProcessor.collectAsState()
    SettingsChipRow(KMR.strings.garasu_upscale_processor) {
        listOf(
            GarasuUpscaler.PROCESSOR_GPU to KMR.strings.garasu_upscale_processor_gpu,
            GarasuUpscaler.PROCESSOR_NPU to KMR.strings.garasu_upscale_processor_npu,
        ).forEach { (value, label) ->
            FilterChip(
                selected = processor == value,
                onClick = { screenModel.preferences.garasuUpscaleProcessor.set(value) },
                label = { Text(stringResource(label)) },
            )
        }
    }
    if (processor != GarasuUpscaler.PROCESSOR_NPU) return
    val error = MediaTekNpu.lastError
    val note = when {
        !hasModel -> stringResource(KMR.strings.garasu_upscale_npu_no_model)
        error != null -> stringResource(KMR.strings.garasu_upscale_npu_failed, error)
        else -> stringResource(KMR.strings.garasu_upscale_npu_summary)
    }
    Text(
        text = note,
        style = MaterialTheme.typography.bodySmall,
        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
    )
    if (error != null) {
        TextButton(
            onClick = { MediaTekNpu.retry() },
            modifier = Modifier.padding(horizontal = 12.dp),
        ) {
            Text(stringResource(KMR.strings.garasu_upscale_npu_retry))
        }
    }
}
// KMK <--

private fun getColorValue(currentColor: Int, color: Int, mask: Long, bitShift: Int): Int {
    return (color shl bitShift) or (currentColor and mask.inv().toInt())
}
private const val ALPHA_MASK: Long = 0xFF000000
private const val RED_MASK: Long = 0x00FF0000
private const val GREEN_MASK: Long = 0x0000FF00
private const val BLUE_MASK: Long = 0x000000FF
