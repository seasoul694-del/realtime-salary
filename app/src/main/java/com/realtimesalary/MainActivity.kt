package com.realtimesalary

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import com.realtimesalary.core.DebugMetrics
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.domain.SessionController
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.RealTimeSalaryApp
import com.realtimesalary.ui.recovery.RecordGuardEffect
import com.realtimesalary.ui.recovery.RecoveryHost
import com.realtimesalary.ui.theme.RealTimeSalaryTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 唯一的 Activity。
 *
 * 四处职责：
 * - 建立界面状态持有者 [AppState]，底层计时引擎与仓储由 [SessionController.getInstance] 提供；
 * - 把前台与后台的切换转成 [resumed] 流，界面据此把每秒刷新限定在 RESUMED（9.3）；
 * - 首次 onResume 时记录冷启动耗时，供 debug 自检页展示（2026-12-08 变更记录）；
 * - M6 的启动恢复入口：装配记录保护（落盘审计与 30 秒心跳）并挂载恢复对话框。
 */
class MainActivity : ComponentActivity() {

    private val resumedState = MutableStateFlow(false)

    /** 是否处于 RESUMED，界面用它启停每秒刷新。 */
    private val resumed: StateFlow<Boolean> = resumedState.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 状态栏与导航栏使用 4.6.2 的背景色 #000000，图标固定为浅色，不随系统深浅色变化。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(Color.BLACK),
        )
        val controller = SessionController.getInstance(this)
        val repository = SalaryRepository.getInstance(this)
        setContent {
            RealTimeSalaryTheme {
                val appState = remember {
                    AppState(controller = controller, repository = repository, resumed = resumed)
                }
                DisposableEffect(appState) {
                    onDispose { appState.close() }
                }
                RealTimeSalaryApp(appState)
                // M6 启动恢复入口（第 1、3、4 条）：先装配记录保护，再处理未结束会话与账本回退。
                RecordGuardEffect(repository = repository)
                RecoveryHost(controller = controller, repository = repository)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        DebugMetrics.onFirstResume()
        resumedState.value = true
    }

    override fun onPause() {
        resumedState.value = false
        super.onPause()
    }
}
