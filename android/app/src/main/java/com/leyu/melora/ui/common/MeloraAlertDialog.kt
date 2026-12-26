package com.leyu.melora.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.SystemBarsVisibility
import com.leyu.melora.ui.theme.currentMeloraSheetPalette

/** 确认/输入弹窗统一沿用调用页面的尺寸与材质；原生 Dialog 禁用重播动画并避开系统栏抖动。 */
@Composable
internal fun MeloraAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
    containerColor: Color,
    shape: Shape = AlertDialogDefaults.shape,
) {
    val palette = currentMeloraSheetPalette()
    val eInk = palette.isEInk
    val resolvedContainer = if (eInk) Color.White else containerColor
    val contentDensity = LocalDensity.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val systemDensity = LocalResources.current.displayMetrics.density
    val windowDensity = remember(systemDensity, configuration.fontScale) { Density(context) }
    val dialogPaneTitle = stringResource(android.R.string.dialog_alert_title)
    val useGlass = !eInk && glassBackdropSource(resolvedContainer) != null
    val lightFrost = useGlass && resolvedContainer.luminance() > 0.5f
    val glassScrim = when {
        lightFrost -> LightSheetFrost.scrim
        useGlass -> Color.Black.copy(alpha = glassScrimAlpha(resolvedContainer))
        else -> Color.Transparent
    }
    CompositionLocalProvider(LocalDensity provides windowDensity) {
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(decorFitsSystemWindows = false),
        ) {
            SystemBarsVisibility()
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect {
                // 避免从后台切回前台时重播系统默认弹窗入场动画，并在关闭模糊时恢复遮罩。
                window?.setWindowAnimations(0)
                window?.setDimAmount(
                    when {
                        useGlass -> glassScrim.alpha
                        eInk -> 0.25f
                        else -> 0.32f
                    },
                )
            }
            CompositionLocalProvider(LocalDensity provides contentDensity) {
                val pane = Modifier.imePadding().widthIn(min = 280.dp, max = 560.dp)
                    .semantics { paneTitle = dialogPaneTitle }
                Surface(
                    modifier = if (useGlass) {
                        pane.glassPanel(
                            baseColor = if (lightFrost) LightSheetFrost.base else resolvedContainer,
                            shape = shape,
                            backdropScrim = glassScrim,
                            frostTint = if (lightFrost) LightSheetFrost.tint else Color.Unspecified,
                        )
                    } else {
                        pane
                    },
                    shape = shape,
                    color = if (useGlass) Color.Transparent else resolvedContainer,
                    contentColor = palette.textMain,
                    tonalElevation = 0.dp,
                    border = if (eInk) MeloraAppearance.cardBorder else null,
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
                        CompositionLocalProvider(LocalContentColor provides palette.textMain) {
                            ProvideTextStyle(MaterialTheme.typography.headlineSmall, title)
                        }
                        Spacer(Modifier.height(16.dp))
                        Box(Modifier.padding(bottom = 24.dp)) {
                            CompositionLocalProvider(LocalContentColor provides palette.textSub) {
                                ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
                            }
                        }
                        CompositionLocalProvider(LocalContentColor provides palette.brand) {
                            ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                                // 保持 Material 的紧凑宽度；放不下时确认按钮排在取消按钮上方。
                                Layout(
                                    modifier = Modifier.align(Alignment.End),
                                    content = { Box { dismissButton() }; Box { confirmButton() } },
                                ) { measurables, constraints ->
                                    val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
                                    val dismiss = measurables[0].measure(childConstraints)
                                    val confirm = measurables[1].measure(childConstraints)
                                    val rowWidth = dismiss.width + 8.dp.roundToPx() + confirm.width
                                    val stacked = rowWidth > constraints.maxWidth
                                    val width = constraints.constrainWidth(
                                        if (stacked) maxOf(dismiss.width, confirm.width) else rowWidth,
                                    )
                                    val height = constraints.constrainHeight(
                                        if (stacked) confirm.height + 12.dp.roundToPx() + dismiss.height
                                        else maxOf(dismiss.height, confirm.height),
                                    )
                                    layout(width, height) {
                                        confirm.placeRelative(width - confirm.width, 0)
                                        dismiss.placeRelative(
                                            if (stacked) width - dismiss.width else 0,
                                            if (stacked) confirm.height + 12.dp.roundToPx() else 0,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
