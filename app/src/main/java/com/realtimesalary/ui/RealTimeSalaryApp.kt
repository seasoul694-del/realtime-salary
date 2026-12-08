package com.realtimesalary.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.NavDot
import com.realtimesalary.ui.debug.DebugScreen
import com.realtimesalary.ui.home.HomeScreen
import com.realtimesalary.ui.settings.SettingsScreen
import com.realtimesalary.ui.setup.SetupScreen
import com.realtimesalary.ui.stats.StatsScreen
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import kotlinx.coroutines.delay

/** 底部导航的三个入口，对应 4.1 的信息架构。 */
private val TABS: List<String> = listOf("首页", "统计", "设置")

/**
 * 应用根组合，负责四件事：
 * - 启动时调用一次 [AppState.initialize]；
 * - 在 RESUMED 期间每秒调用 [SessionController.tick]，回到前台立即重算一次（9.3、NFR-01）；
 * - 底部导航三个入口与薪资设置页、自检页的压栈；
 * - 按设置应用窗口标志 [android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON]（FR-09）。
 */
@Composable
fun RealTimeSalaryApp(app: AppState) {
    val context = LocalContext.current
    val resumed by app.resumed.collectAsState()
    val settings by app.settings.collectAsState()
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showSetup by rememberSaveable { mutableStateOf(false) }
    var showDebug by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        app.initialize()
    }
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        // 立即重算一次，然后每秒刷新；离开 RESUMED 时协程被取消，刷新停止。
        while (true) {
            app.controller.tick()
            delay(1_000L)
        }
    }
    LaunchedEffect(settings.keepScreenOn) {
        WindowFlags.setKeepScreenOn(context, settings.keepScreenOn)
    }

    BackHandler(enabled = showSetup) { showSetup = false }
    BackHandler(enabled = showDebug) { showDebug = false }

    Surface(modifier = Modifier.fillMaxSize(), color = AppColors.Background) {
        when {
            showSetup -> SetupScreen(app = app, onBack = { showSetup = false })
            showDebug -> DebugScreen(app = app, onBack = { showDebug = false })
            else -> Scaffold(
                containerColor = AppColors.Background,
                bottomBar = {
                    BottomBar(selectedIndex = tabIndex, onSelect = { tabIndex = it })
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    when (tabIndex) {
                        0 -> HomeScreen(app = app, onOpenSetup = { showSetup = true })
                        1 -> StatsScreen()
                        else -> SettingsScreen(app = app, onOpenDebug = { showDebug = true })
                    }
                }
            }
        }
    }
}

/**
 * 底部导航：三个入口，首页、统计、设置。
 *
 * 不引入图标库，选中态用主紫圆点与主紫文字表达，未选中态用弱文字。
 */
@Composable
private fun BottomBar(selectedIndex: Int, onSelect: (Int) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Background)
            .navigationBarsPadding(),
    ) {
        Hairline()
        Row(modifier = Modifier.fillMaxWidth().height(56.dp)) {
            TABS.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable { onSelect(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    NavDot(selected = selected)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = label,
                        style = AppType.Caption,
                        color = if (selected) AppColors.PurplePrimary else AppColors.TextWeak,
                    )
                }
            }
        }
    }
}
