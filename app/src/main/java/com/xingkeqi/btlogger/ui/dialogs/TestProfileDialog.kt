package com.xingkeqi.btlogger.ui.dialogs

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xingkeqi.btlogger.R
import com.xingkeqi.btlogger.ui.components.WmButton
import com.xingkeqi.btlogger.ui.components.WmButtonStyle
import com.xingkeqi.btlogger.ui.components.WmPanel
import com.xingkeqi.btlogger.ui.components.WmSegmentedTabs
import com.xingkeqi.btlogger.ui.theme.BtTheme
import com.xingkeqi.btlogger.ui.theme.Dimens
import com.xingkeqi.btlogger.ui.theme.Springs
import com.xingkeqi.btlogger.utils.AncMode
import com.xingkeqi.btlogger.utils.TestProfile

/** 降噪模式的可选项；下标 0 是“未填”，与 [AncMode] 的顺序对齐 */
private val ANC_OPTIONS = listOf<AncMode?>(null) + AncMode.entries

/**
 * 测试档案：填写这次续航测试的固定条件，导出时写进“测试信息”页。
 *
 * Why: 满电续航只在相同条件下可比，音量、降噪、固件、室温任何一项不同都能差出一两个小时。
 * 条件填在这里（一次填写、长期有效），比导出后手改 Excel 更不容易漏。
 */
@Composable
fun TestProfileDialog(
    profile: TestProfile,
    onSave: (TestProfile) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = BtTheme.colors
    var sampleId by remember { mutableStateOf(profile.sampleId) }
    var firmware by remember { mutableStateOf(profile.firmwareVersion) }
    var volume by remember { mutableStateOf(profile.volumePercent?.toString().orEmpty()) }
    var ancIndex by remember { mutableStateOf(ANC_OPTIONS.indexOf(profile.ancMode).coerceAtLeast(0)) }
    var temperature by remember { mutableStateOf(profile.roomTemperature) }
    var tester by remember { mutableStateOf(profile.tester) }
    var note by remember { mutableStateOf(profile.note) }

    WmPanel(
        title = stringResource(id = R.string.test_profile_title),
        onDismissRequest = onDismiss,
        closeContentDescription = stringResource(id = R.string.action_close),
        actions = {
            WmButton(
                text = stringResource(id = R.string.action_cancel),
                onClick = onDismiss,
                style = WmButtonStyle.Secondary
            )
            WmButton(
                text = stringResource(id = R.string.action_save),
                onClick = {
                    onSave(
                        TestProfile(
                            sampleId = sampleId.trim(),
                            firmwareVersion = firmware.trim(),
                            volumePercent = volume.toIntOrNull()?.coerceIn(0, 100),
                            ancMode = ANC_OPTIONS.getOrNull(ancIndex),
                            roomTemperature = temperature.trim(),
                            tester = tester.trim(),
                            note = note.trim()
                        )
                    )
                    onDismiss()
                }
            )
        }
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Dimens.spacingMd)
        ) {
            Text(
                text = stringResource(id = R.string.test_profile_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.ink3
            )
            ProfileField(
                label = stringResource(id = R.string.test_profile_sample_id),
                value = sampleId,
                onValueChange = { sampleId = it },
                placeholder = stringResource(id = R.string.test_profile_sample_id_hint)
            )
            ProfileField(
                label = stringResource(id = R.string.test_profile_firmware),
                value = firmware,
                onValueChange = { firmware = it },
                placeholder = stringResource(id = R.string.test_profile_firmware_hint)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.spacingMd)) {
                ProfileField(
                    label = stringResource(id = R.string.test_profile_volume),
                    value = volume,
                    // 只收数字：设定音量要和记录里的媒体音量对得上，不能带单位
                    onValueChange = { input -> volume = input.filter(Char::isDigit).take(3) },
                    placeholder = stringResource(id = R.string.test_profile_volume_hint),
                    keyboardType = KeyboardType.Number,
                    modifier = Modifier.weight(1f)
                )
                ProfileField(
                    label = stringResource(id = R.string.test_profile_temperature),
                    value = temperature,
                    onValueChange = { temperature = it },
                    placeholder = stringResource(id = R.string.test_profile_temperature_hint),
                    modifier = Modifier.weight(1f)
                )
            }
            Column {
                Text(
                    text = stringResource(id = R.string.test_profile_anc),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.ink2
                )
                Spacer(modifier = Modifier.height(Dimens.spacingXs))
                WmSegmentedTabs(
                    labels = ANC_OPTIONS.map { it?.label ?: stringResource(id = R.string.test_profile_anc_unset) },
                    selectedIndex = ancIndex,
                    onSelect = { ancIndex = it }
                )
            }
            ProfileField(
                label = stringResource(id = R.string.test_profile_tester),
                value = tester,
                onValueChange = { tester = it }
            )
            ProfileField(
                label = stringResource(id = R.string.test_profile_note),
                value = note,
                onValueChange = { note = it },
                placeholder = stringResource(id = R.string.test_profile_note_hint)
            )
        }
    }
}

/**
 * 单行输入框：与搜索框同一套视觉（白底、1px 描边，聚焦时描边变强调色），只是没有图标与清空按钮。
 */
@Composable
private fun ProfileField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text
) {
    val colors = BtTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        targetValue = if (focused) colors.accent else colors.line,
        animationSpec = Springs.snappy(),
        label = "profileFieldBorder"
    )
    val shape = RoundedCornerShape(Dimens.radiusInput)
    val textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.ink)

    Column(modifier = modifier) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = colors.ink2)
        Spacer(modifier = Modifier.height(Dimens.spacingXs))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = textStyle,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier
                        .height(Dimens.inputHeight)
                        .clip(shape)
                        .background(colors.surface)
                        .border(Dimens.stroke, borderColor, shape)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(
                            text = placeholder,
                            style = textStyle,
                            color = colors.ink3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    innerTextField()
                }
            }
        )
    }
}
