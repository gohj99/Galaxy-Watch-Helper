package com.gohj99.galaxywatchhelper.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import androidx.wear.compose.navigation.rememberSwipeDismissableNavHostState
import com.gohj99.galaxywatchhelper.ui.main.MainScreen
import com.gohj99.galaxywatchhelper.ui.main.settings.AppHookListPage
import com.gohj99.galaxywatchhelper.ui.main.settings.AppHookSettingsPage
import com.gohj99.galaxywatchhelper.ui.main.settings.FrameworkInstallerRoute
import com.gohj99.galaxywatchhelper.ui.main.settings.FreecessLogsRoute
import com.gohj99.galaxywatchhelper.ui.main.settings.FreecessLogDetailRoute
import com.gohj99.galaxywatchhelper.ui.main.settings.FreecessSettingsRoute
import com.gohj99.galaxywatchhelper.ui.main.settings.WearVpnSettingsRoute
import com.gohj99.galaxywatchhelper.ui.main.settings.NfcToolsPage
import com.gohj99.galaxywatchhelper.ui.main.settings.WebViewSettingsPage
import com.gohj99.galaxywatchhelper.ui.main.settings.DocumentsProviderSettingsPage
import com.gohj99.galaxywatchhelper.ui.main.settings.DirtyFragSettingsPage
import com.gohj99.galaxywatchhelper.ui.main.settings.SettingsPage
import com.gohj99.galaxywatchhelper.ui.main.settings.WalletActivitySelectionRoute
import com.gohj99.galaxywatchhelper.ui.main.settings.WalletAppSelectionRoute
import com.gohj99.galaxywatchhelper.ui.main.settings.WalletRedirectionRoute
import com.gohj99.galaxywatchhelper.ui.theme.GalaxyWatchHelperTheme
import com.gohj99.galaxywatchhelper.ui.main.settings.UpdateCheckPage
import com.gohj99.galaxywatchhelper.runtime.UpdateManager
import com.gohj99.galaxywatchhelper.utils.GlobalAppState
import com.gohj99.galaxywatchhelper.utils.LocalMainScreenState
import com.gohj99.galaxywatchhelper.utils.LocalGlobalAppState
import com.gohj99.galaxywatchhelper.utils.ModuleManager
import com.gohj99.galaxywatchhelper.utils.MainViewModel
import kotlin.getValue

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private var appState: GlobalAppState? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        // 初始化启动页
        val splashScreen = installSplashScreen()
        // 设置停留条件 (Condition)
        splashScreen.setKeepOnScreenCondition {
            // 只要 isLoading.value 是 true，就会一直显示启动图标
            viewModel.isLoading.value
        }
        super.onCreate(savedInstanceState)
        UpdateManager.checkOnStartup(applicationContext)
        setContent {
            GalaxyWatchHelperTheme {
                val navController = rememberSwipeDismissableNavController()
                val navHostState = rememberSwipeDismissableNavHostState()

                // 初始化"数据共享区域"
                val appState = remember { GlobalAppState() }
                appState.navController = navController
                this@MainActivity.appState = appState

                val startupError by viewModel.startupError.collectAsState()
                val updateSnapshot = UpdateManager.state

                LaunchedEffect(updateSnapshot.openUpdatePage) {
                    if (updateSnapshot.openUpdatePage) {
                        navController.navigate(Destinations.UPDATE) { launchSingleTop = true }
                        UpdateManager.consumeAutoOpenRequest()
                    }
                }

                CompositionLocalProvider(
                    LocalGlobalAppState provides appState,
                    LocalMainScreenState provides ModuleManager,
                    LocalNavController provides navController,
                ) {
                    AppScaffold {
                        SwipeDismissableNavHost(
                            navController = navController,
                            state = navHostState,
                            startDestination = Destinations.HOME,
                        ) {
                            composable(Destinations.HOME) {
                                MainScreen()
                            }
                            composable(Destinations.SETTINGS) {
                                SettingsPage()
                            }
                            composable(Destinations.APP_HOOKS) {
                                AppHookListPage()
                            }
                            composable(Destinations.APP_HOOK_DETAIL) { entry ->
                                AppHookSettingsPage(entry.arguments?.getString("packageName").orEmpty())
                            }
                            composable(Destinations.FRAMEWORK_INSTALLER) {
                                FrameworkInstallerRoute()
                            }
                            composable(Destinations.WALLET_REDIRECTION) {
                                WalletRedirectionRoute()
                            }
                            composable(Destinations.FREECESS_SETTINGS) {
                                FreecessSettingsRoute()
                            }
                            composable(Destinations.WEAR_VPN_SETTINGS) {
                                WearVpnSettingsRoute()
                            }
                            composable(Destinations.NFC_TOOLS) {
                                NfcToolsPage()
                            }
                            composable(Destinations.WEBVIEW_SETTINGS) {
                                WebViewSettingsPage()
                            }
                            composable(Destinations.DIRTYFRAG_SETTINGS) {
                                DirtyFragSettingsPage()
                            }
                            composable(Destinations.DOCUMENTS_SETTINGS) {
                                DocumentsProviderSettingsPage()
                            }
                            composable(Destinations.FREECESS_LOGS) {
                                FreecessLogsRoute()
                            }
                            composable(Destinations.FREECESS_LOG_DETAIL_ROUTE) { entry ->
                                FreecessLogDetailRoute(entry.arguments?.getString("fileName").orEmpty())
                            }
                            composable(Destinations.WALLET_APP_SELECTION) {
                                WalletAppSelectionRoute()
                            }
                            composable(Destinations.WALLET_ACTIVITY_SELECTION_ROUTE) { entry ->
                                WalletActivitySelectionRoute(entry.arguments?.getString("packageName").orEmpty())
                            }
                            composable(Destinations.ABOUT) {
                                AboutPage()
                            }
                            composable(Destinations.UPDATE) {
                                UpdateCheckPage()
                            }
                        }

                        // 全局错误对话框，覆盖在所有页面之上
                        ErrorDialog(
                            error = startupError,
                            onDismiss = viewModel::dismissStartupError,
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        UpdateManager.onActivityResumed(this)
    }
}
