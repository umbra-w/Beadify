package com.perlerbeads.generator

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.perlerbeads.generator.navigation.Screen
import com.perlerbeads.generator.ui.board.BoardWorkScreen
import com.perlerbeads.generator.ui.crop.CropScreen
import com.perlerbeads.generator.ui.editor.AppViewModel
import com.perlerbeads.generator.ui.editor.EditorScreen
import com.perlerbeads.generator.ui.home.HomeScreen
import com.perlerbeads.generator.ui.palette.PaletteManagerScreen
import com.perlerbeads.generator.ui.projects.ProjectsScreen
import com.perlerbeads.generator.ui.settings.SettingsScreen
import com.perlerbeads.generator.ui.text.TextBeadsScreen
import com.perlerbeads.generator.ui.theme.PerlerBeadsTheme

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()

    override fun onStop() {
        if (!isChangingConfigurations) vm.keepDraft()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        super.onCreate(savedInstanceState)
        vm.restoreDraft()
        setContent {
            PerlerBeadsTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    // 系统返回键 / 左滑手势 → 精准返回上一功能页（由全局返回栈管理）
                    BackHandler(vm.canGoBack()) {
                        vm.goBack()
                    }

                    // 编辑器有自己的 Snackbar，导入或生成失败时用户还在来源页。
                    if (vm.screen != Screen.Editor) {
                        vm.toast?.let { message ->
                            androidx.compose.runtime.LaunchedEffect(message) {
                                android.widget.Toast.makeText(this@MainActivity, message, android.widget.Toast.LENGTH_LONG).show()
                                vm.consumeToast()
                            }
                        }
                    }

                    when (vm.screen) {
                        Screen.Home -> HomeScreen(vm)
                        Screen.Crop -> CropScreen(vm)
                        Screen.Settings, Screen.Palette -> {
                            // 从豆仓回来后，保留当前图片的高级设置展开状态和滚动位置。
                            val settingsState = rememberSaveableStateHolder()
                            if (vm.screen == Screen.Settings) {
                                settingsState.SaveableStateProvider("settings") { SettingsScreen(vm) }
                            } else PaletteManagerScreen(vm)
                        }
                        Screen.Editor -> EditorScreen(vm)
                        Screen.BoardWork -> BoardWorkScreen(vm)
                        Screen.TextBeads -> TextBeadsScreen(vm)
                        Screen.Projects -> ProjectsScreen(vm)
                    }
                }
            }
        }
    }
}
