package com.realtimesalary.ui.recovery

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.RecoveryDecision
import com.realtimesalary.domain.RecoveryInfo
import com.realtimesalary.domain.RecoveryOption
import com.realtimesalary.domain.RecoveryPlanner
import com.realtimesalary.domain.SessionController
import com.realtimesalary.ui.components.PrimaryActionButton
import com.realtimesalary.ui.components.TextAction
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import kotlinx.coroutines.launch

/** 恢复对话框与存储回退提示的日志标签，用于真机 logcat 取证。 */
private const val TAG = "RecoveryHost"

/**
 * 6.2 与 6.3 的启动恢复入口，挂在 Activity 根组合之下，由 `MainActivity` 装配。
 *
 * 两种提示按优先级排列：
 * 1. 账本里存在未结束会话时先弹 [RecoveryDialog]，必须三选一（或异常时二选一），
 *    处理完成前不显示其他提示，对应 FR-20；
 * 2. 没有待恢复会话时，若账本来自备份或按默认重建，再弹一次 [StorageFallbackDialog]，
 *    对应 6.3 最后一行“回退并提示”。
 *
 * 本组合只读取 [SessionController.uiState] 与 [SalaryRepository.loadResult]，
 * 不改动引擎与仓储；所有结算动作都转发到 M2 已实现的恢复接口。
 */
@Composable
fun RecoveryHost(
    controller: SessionController,
    repository: SalaryRepository,
) {
    val engineState by controller.uiState.collectAsState()
    val loadResult by repository.loadResult.collectAsState()
    val scope = rememberCoroutineScope()

    var errorHint by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var storageAcknowledged by rememberSaveable { mutableStateOf(false) }

    val recovery = engineState.recovery
    val load = loadResult

    LaunchedEffect(recovery?.sessionId) {
        if (recovery != null) {
            val decision = RecoveryPlanner.decide(recovery)
            Log.i(
                TAG,
                "启动恢复：会话 ${recovery.sessionId}，心跳状态 ${decision.status}，" +
                    "最后心跳 ${recovery.lastHeartbeatWallMs}，已记录 ${recovery.recordedElapsedMs}ms，" +
                    "选项 ${decision.options}",
            )
        }
    }
    LaunchedEffect(load?.source, load?.warnings) {
        if (load != null && RecoveryFormat.shouldPrompt(load)) {
            Log.w(TAG, "存储回退：来源 ${load.source}，提示 ${load.warnings}")
        }
    }

    if (recovery != null) {
        val decision = remember(recovery) { RecoveryPlanner.decide(recovery) }
        RecoveryDialog(
            recovery = recovery,
            decision = decision,
            error = errorHint,
            busy = busy,
            onChoose = choose@{ option ->
                if (busy) return@choose
                busy = true
                errorHint = null
                scope.launch {
                    val result = when (option) {
                        RecoveryOption.SETTLE_AT_SUGGESTED -> controller.resolveRecoveryAtSuggested()
                        RecoveryOption.SETTLE_AT_NOW -> controller.resolveRecoveryAtNow()
                        RecoveryOption.RESUME -> controller.resumeRecoveredPausedSession()
                        RecoveryOption.END_PAUSED -> controller.endRecoveredPausedSession()
                        RecoveryOption.DISCARD -> controller.discardRecoveredSession()
                    }
                    Log.i(TAG, "恢复处理：选择 $option，结果 $result")
                    if (result is OperationResult.Failed) {
                        errorHint = result.message
                    }
                    busy = false
                }
            },
        )
    } else if (!storageAcknowledged && load != null && RecoveryFormat.shouldPrompt(load)) {
        StorageFallbackDialog(
            load = load,
            onDismiss = { storageAcknowledged = true },
        )
    }
}

/**
 * 6.2 的恢复对话框。
 *
 * 用自定义 [Dialog] 而不是 AlertDialog，是为了三个选项都能带一行说明，
 * 并且必须做出选择：返回键与点击对话框外部都不关闭（[DialogProperties]），
 * 对应 FR-20“启动时若检测到未结束会话，弹出恢复确认”。
 */
@Composable
private fun RecoveryDialog(
    recovery: RecoveryInfo,
    decision: RecoveryDecision,
    error: String?,
    busy: Boolean,
    onChoose: (RecoveryOption) -> Unit,
) {
    Dialog(
        onDismissRequest = { /* 6.2：必须选择一项，不允许点外部关闭。 */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(AppColors.Card)
                .padding(20.dp),
        ) {
            Text(
                text = RecoveryFormat.RECOVERY_TITLE,
                style = AppType.Title,
                color = AppColors.TextPrimary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = RecoveryFormat.recoveryMessage(recovery, decision),
                style = AppType.Body,
                color = AppColors.TextSecondary,
            )
            if (error != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "处理失败：$error",
                    style = AppType.Caption,
                    color = AppColors.TextSecondary,
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            decision.options.forEach { option ->
                // 主操作：运行态的「按建议时间结算」与暂停态的「继续计时」。
                if (option == RecoveryOption.SETTLE_AT_SUGGESTED || option == RecoveryOption.RESUME) {
                    PrimaryActionButton(
                        text = RecoveryFormat.optionLabel(option),
                        onClick = { onChoose(option) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                    )
                } else {
                    TextAction(
                        text = RecoveryFormat.optionLabel(option),
                        onClick = { onChoose(option) },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (option == RecoveryOption.SETTLE_AT_NOW ||
                            option == RecoveryOption.END_PAUSED
                        ) {
                            AppColors.PurpleLight
                        } else {
                            AppColors.TextSecondary
                        },
                        enabled = !busy,
                    )
                }
                Text(
                    text = RecoveryFormat.optionDescription(decision, option),
                    style = AppType.Caption,
                    color = AppColors.TextWeak,
                    modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
                )
            }
        }
    }
}

/**
 * 6.3 的存储回退提示：只做告知，确认后不再重复弹出。
 *
 * 在本进程内用 `rememberSaveable` 记录已确认状态，旋转屏幕不会重复弹出；
 * 回退结果已经写回主账本，下次启动读取到的是修复后的文件，不会反复提示。
 */
@Composable
private fun StorageFallbackDialog(
    load: LedgerLoad,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = RecoveryFormat.storageTitle(load.source),
                style = AppType.Title,
                color = AppColors.TextPrimary,
            )
        },
        text = {
            Text(
                text = RecoveryFormat.storageMessage(load.source, load.warnings),
                style = AppType.Body,
                color = AppColors.TextSecondary,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.PurplePrimary),
            ) {
                Text(
                    text = RecoveryFormat.STORAGE_ACKNOWLEDGE,
                    style = AppType.ButtonLabel,
                )
            }
        },
        containerColor = AppColors.Card,
        titleContentColor = AppColors.TextPrimary,
        textContentColor = AppColors.TextSecondary,
    )
}
