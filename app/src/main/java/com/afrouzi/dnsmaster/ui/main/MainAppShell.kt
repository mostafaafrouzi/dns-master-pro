package com.afrouzi.dnsmaster.ui.main

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.afrouzi.dnsmaster.data.repository.DnsRepository
import com.afrouzi.dnsmaster.theme.*
import com.afrouzi.dnsmaster.ui.screens.*

enum class AppTab {
    HOME,
    SERVERS,
    SPEED_TEST,
    CUSTOM_DNS,
    SPLIT_TUNNEL,
    SETTINGS
}

@Composable
fun MainAppShell() {
    val context = LocalContext.current
    val repository = remember { DnsRepository.getInstance(context) }

    val language by repository.languageFlow.collectAsState(initial = remember { DnsRepository.currentLanguage.value })
    val themePreference by repository.themeFlow.collectAsState(initial = "dark")

    val isPersian = language == "fa"
    val layoutDirection = if (isPersian) LayoutDirection.Rtl else LayoutDirection.Ltr

    var currentTab by rememberSaveable { mutableStateOf(AppTab.HOME) }

    BackHandler(enabled = currentTab != AppTab.HOME) {
        currentTab = when (currentTab) {
            AppTab.CUSTOM_DNS -> AppTab.SERVERS
            AppTab.SPLIT_TUNNEL -> AppTab.SETTINGS
            else -> AppTab.HOME
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
        DnsMasterTheme(themePreference = themePreference, isPersian = isPersian) {
            Scaffold(
                contentWindowInsets = WindowInsets.statusBars,
                bottomBar = {
                    if (currentTab != AppTab.CUSTOM_DNS && currentTab != AppTab.SPLIT_TUNNEL) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                            ) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                )
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    tonalElevation = 0.dp,
                                    windowInsets = WindowInsets(0, 0, 0, 0),
                                    modifier = Modifier.height(58.dp)
                                ) {
                                    val itemColors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = AppleBlue,
                                        selectedTextColor = AppleBlue,
                                        unselectedIconColor = AppleGray,
                                        unselectedTextColor = AppleGray,
                                        indicatorColor = Color.Transparent
                                    )

                                    NavigationBarItem(
                                        selected = currentTab == AppTab.HOME,
                                        onClick = { currentTab = AppTab.HOME },
                                        icon = { Icon(Icons.Default.Home, contentDescription = "Home", modifier = Modifier.size(23.dp)) },
                                        label = {
                                            Text(
                                                text = if (isPersian) "خانه" else "Home",
                                                fontSize = 11.sp,
                                                fontWeight = if (currentTab == AppTab.HOME) FontWeight.SemiBold else FontWeight.Medium
                                            )
                                        },
                                        colors = itemColors
                                    )

                                    NavigationBarItem(
                                        selected = currentTab == AppTab.SERVERS,
                                        onClick = { currentTab = AppTab.SERVERS },
                                        icon = { Icon(Icons.Default.Dns, contentDescription = "Servers", modifier = Modifier.size(23.dp)) },
                                        label = {
                                            Text(
                                                text = if (isPersian) "سرورها" else "Servers",
                                                fontSize = 11.sp,
                                                fontWeight = if (currentTab == AppTab.SERVERS) FontWeight.SemiBold else FontWeight.Medium
                                            )
                                        },
                                        colors = itemColors
                                    )

                                    NavigationBarItem(
                                        selected = currentTab == AppTab.SPEED_TEST,
                                        onClick = { currentTab = AppTab.SPEED_TEST },
                                        icon = { Icon(Icons.Default.Speed, contentDescription = "Speed Test", modifier = Modifier.size(23.dp)) },
                                        label = {
                                            Text(
                                                text = if (isPersian) "تست سرعت" else "Speed Test",
                                                fontSize = 11.sp,
                                                fontWeight = if (currentTab == AppTab.SPEED_TEST) FontWeight.SemiBold else FontWeight.Medium
                                            )
                                        },
                                        colors = itemColors
                                    )

                                    NavigationBarItem(
                                        selected = currentTab == AppTab.SETTINGS,
                                        onClick = { currentTab = AppTab.SETTINGS },
                                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings", modifier = Modifier.size(23.dp)) },
                                        label = {
                                            Text(
                                                text = if (isPersian) "تنظیمات" else "Settings",
                                                fontSize = 11.sp,
                                                fontWeight = if (currentTab == AppTab.SETTINGS) FontWeight.SemiBold else FontWeight.Medium
                                            )
                                        },
                                        colors = itemColors
                                    )
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Crossfade(
                    targetState = currentTab,
                    modifier = Modifier.padding(innerPadding),
                    label = "tab_crossfade"
                ) { tab ->
                    when (tab) {
                        AppTab.HOME -> HomeScreen(
                            repository = repository,
                            onNavigateToServers = { currentTab = AppTab.SERVERS },
                            onNavigateToSpeedTest = { currentTab = AppTab.SPEED_TEST },
                            isPersian = isPersian
                        )
                        AppTab.SERVERS -> DnsListScreen(
                            repository = repository,
                            onNavigateToAddCustom = { currentTab = AppTab.CUSTOM_DNS },
                            isPersian = isPersian
                        )
                        AppTab.SPEED_TEST -> SpeedTestScreen(
                            repository = repository,
                            isPersian = isPersian
                        )
                        AppTab.CUSTOM_DNS -> CustomDnsScreen(
                            repository = repository,
                            onNavigateBack = { currentTab = AppTab.SERVERS },
                            isPersian = isPersian
                        )
                        AppTab.SPLIT_TUNNEL -> SplitTunnelScreen(
                            repository = repository,
                            onBackClick = { currentTab = AppTab.SETTINGS }
                        )
                        AppTab.SETTINGS -> SettingsScreen(
                            repository = repository,
                            onNavigateToSplitTunnel = { currentTab = AppTab.SPLIT_TUNNEL },
                            isPersian = isPersian
                        )
                    }
                }
            }
        }
    }
}
