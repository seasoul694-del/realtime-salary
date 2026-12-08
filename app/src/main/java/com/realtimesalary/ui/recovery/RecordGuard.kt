package com.realtimesalary.ui.recovery

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.realtimesalary.data.LedgerSaveAudit
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.domain.HeartbeatKeeper

private const val TAG = "RecordGuard"

/**
 * 6.1 三重机制的装配点：落盘审计与 30 秒心跳。
 *
 * 两件事都在这里做，因为它们都只依赖进程级单例，与界面生命周期无关：
 * - 落盘审计：引擎每次写账本（开始、暂停、继续、结束、每 30 秒心跳）都会经仓储写入，
 *   成功后在 logcat 先输出本回调的日志，随后引擎才切换计时态并触发前台服务启动日志，
 *   据此可证明 6.1 第 1 条“写入完成才切换到计时态”；
 * - 心跳协程：[HeartbeatKeeper.getInstance] 是进程级单例，界面退到后台、从最近任务划掉后
 *   仍然继续，进程被系统杀死时最后写盘距今不超过 30 秒，对应 NFR-04。
 *
 * [LaunchedEffect] 只负责在进程内首次进入组合时拉起一次；`start` 幂等，
 * Activity 重建不会产生第二个心跳循环。
 */
@Composable
fun RecordGuardEffect(repository: SalaryRepository) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        repository.saveAudit = LedgerSaveAudit { ledger ->
            Log.i(
                TAG,
                "账本已落盘：sessions=${ledger.sessions.size} " +
                    "activeSessionId=${ledger.activeSessionId} " +
                    "lastHeartbeat=${ledger.lastHeartbeatWallMs}",
            )
        }
        val started = HeartbeatKeeper.getInstance(context).start()
        Log.i(TAG, if (started) "30 秒心跳协程已启动" else "30 秒心跳协程已在运行")
    }
}
