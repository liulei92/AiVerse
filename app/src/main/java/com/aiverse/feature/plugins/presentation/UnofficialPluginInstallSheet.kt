package com.aiverse.feature.plugins.presentation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aiverse.R
import com.aiverse.core.theme.LocalUIDensityTokens
import com.aiverse.core.theme.Radius
import com.aiverse.core.theme.Spacing
import com.aiverse.core.theme.semanticColors
import com.aiverse.core.ui.AdaptiveModalBottomSheet
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Check
import compose.icons.feathericons.Shield
import kotlin.math.ceil

/** 非官方插件安装前必须阅读的时长：读完才允许继续。 */
private const val READ_SECONDS = 3

private const val STEP_INFO = 0
private const val STEP_RISK = 1
private const val STEP_READ = 2
private const val STEP_COUNT = 3

/**
 * 非官方插件安装确认：对齐 AiCode 的三步提示（信息 → 风险 → 确认），
 * 第三步不用手输仓库地址，改成必须停留阅读 [READ_SECONDS] 秒才能继续。
 *
 * 每一步切换走横向滑入淡入，阅读门是一圈环形进度 + 剩余秒数；
 * 走完进度条后按钮从「阅读 N 秒」变成「安装」，不需要再点一次确认勾选。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnofficialPluginInstallSheet(
    item: PluginStoreItem,
    languageTag: String,
    installing: Boolean,
    trailingLabel: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val t = LocalUIDensityTokens.current
    var step by rememberSaveable(item.source.id, item.plugin.id) { mutableIntStateOf(STEP_INFO) }
    // 阅读进度只在本次弹层里累计；关掉重开会重新计时，避免「划走再回来」直接绕过提示。
    val readProgress = remember(item.source.id, item.plugin.id) { Animatable(0f) }
    val readDone = readProgress.value >= 1f
    val wholeSecondsLeft = ceil((1f - readProgress.value) * READ_SECONDS).toInt().coerceAtLeast(0)

    LaunchedEffect(step) {
        if (step == STEP_READ && readProgress.value < 1f) {
            readProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = READ_SECONDS * 1000, easing = LinearEasing)
            )
        }
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = { if (!installing) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.semanticColors.cardSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.82f).dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Text(
                    text = stringResource(
                        R.string.plugins_unofficial_install_title,
                        item.plugin.name.resolve(languageTag)
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(
                        R.string.plugins_unofficial_install_step,
                        step + 1,
                        STEP_COUNT
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        (slideInHorizontally { width -> width / 4 } + fadeIn()) togetherWith
                            (slideOutHorizontally { width -> -width / 4 } + fadeOut())
                    },
                    label = "unofficial-install-step"
                ) { current ->
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        when (current) {
                            STEP_INFO -> UnofficialInstallInfoStep(item, languageTag, t.scale(64))
                            STEP_RISK -> UnofficialInstallRiskStep(item)
                            else -> UnofficialInstallReadStep(
                                progress = readProgress.value,
                                secondsLeft = wholeSecondsLeft,
                                done = readDone
                            )
                        }
                    }
                }
            }

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                TextButton(onClick = onDismiss, enabled = !installing) {
                    Text(stringResource(R.string.plugins_unofficial_cancel))
                }
                Button(
                    onClick = {
                        when (step) {
                            STEP_INFO -> step = STEP_RISK
                            STEP_RISK -> step = STEP_READ
                            else -> onConfirm()
                        }
                    },
                    enabled = when (step) {
                        STEP_READ -> readDone && !installing
                        else -> !installing
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        when (step) {
                            STEP_INFO -> stringResource(R.string.plugins_unofficial_continue)
                            STEP_RISK -> stringResource(R.string.plugins_unofficial_acknowledge)
                            else -> when {
                                installing -> stringResource(R.string.plugins_installing)
                                readDone -> trailingLabel ?: stringResource(R.string.plugins_install)
                                else -> stringResource(R.string.plugins_unofficial_read_button, wholeSecondsLeft)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun UnofficialInstallInfoStep(
    item: PluginStoreItem,
    languageTag: String,
    logoBoxSize: Dp
) {
    val versionText = pluginVersionText(item.plugin.version)
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(logoBoxSize)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(Radius.mdLarge)
                ),
            contentAlignment = Alignment.Center
        ) {
            PluginStoreIconContent(
                logo = item.plugin.logo,
                iconName = item.plugin.icon,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                iconSize = logoBoxSize / 2,
                shape = RoundedCornerShape(Radius.mdLarge)
            )
        }
    }
    Text(
        text = item.plugin.name.resolve(languageTag),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
    )
    Text(
        text = "$versionText · ${item.plugin.author}",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        text = item.plugin.description.resolve(languageTag),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface
    )
    HorizontalDivider()
    Text(
        text = stringResource(R.string.plugins_store_detail_source),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        text = item.plugin.repository,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface
    )
    Text(
        text = stringResource(R.string.plugins_store_detail_index_source) + "  " + item.source.name,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun UnofficialInstallRiskStep(item: PluginStoreItem) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.semanticColors.warningContainer,
        contentColor = MaterialTheme.semanticColors.onWarningContainer,
        shape = RoundedCornerShape(Radius.mdLarge)
    ) {
        Row(
            modifier = Modifier.padding(Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.Top
        ) {
            Icon(FeatherIcons.AlertCircle, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.plugins_unofficial_risk_notice),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
    Text(
        text = stringResource(R.string.plugins_unofficial_risk_execution),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        text = stringResource(R.string.plugins_unofficial_risk_source),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        text = stringResource(R.string.plugins_unofficial_risk_files),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(Radius.mdLarge)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = stringResource(R.string.plugins_unofficial_risk_footer),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.plugins_store_detail_source) + "  " + item.plugin.repository,
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = stringResource(R.string.plugins_store_detail_index_source) + "  " + item.source.name,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun UnofficialInstallReadStep(progress: Float, secondsLeft: Int, done: Boolean) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(96.dp)) {
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(96.dp),
                strokeWidth = 4.dp,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            if (done) {
                Icon(
                    imageVector = FeatherIcons.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            } else {
                Text(
                    text = secondsLeft.toString(),
                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 34.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = FeatherIcons.Shield,
                contentDescription = null,
                tint = MaterialTheme.semanticColors.subtleText,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = stringResource(R.string.plugins_unofficial_read_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = if (done) {
                stringResource(R.string.plugins_unofficial_read_done)
            } else {
                stringResource(R.string.plugins_unofficial_read_wait, secondsLeft)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = if (done) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        Spacer(Modifier.height(Spacing.xs))
    }
}
