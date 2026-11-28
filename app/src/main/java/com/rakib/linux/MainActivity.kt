package com.rakib.linux

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.screens.AppsScreen
import com.rakib.linux.ui.screens.DebImportScreen
import com.rakib.linux.ui.screens.DiagnosticsScreen
import com.rakib.linux.ui.screens.GuiScreen
import com.rakib.linux.ui.screens.HomeScreen
import com.rakib.linux.ui.screens.OnboardingScreen
import com.rakib.linux.ui.screens.SettingsScreen
import com.rakib.linux.ui.screens.TerminalScreen
import com.rakib.linux.ui.theme.RakibLinuxTheme
import com.rakib.linux.ui.theme.RlBackground
import kotlinx.coroutines.launch

data class DrawerEntry(val route: String, val label: String, val icon: ImageVector)

private val DRAWER_ITEMS = listOf(
    DrawerEntry("home", "Home", Icons.Default.Home),
    DrawerEntry("terminal", "Terminal", Icons.Default.Terminal),
    DrawerEntry("gui", "GUI Desktop", Icons.Default.DesktopWindows),
    DrawerEntry("apps", "Apps", Icons.Default.Apps),
    DrawerEntry("import", "Import .deb", Icons.Default.FileDownload),
    DrawerEntry("diagnostics", "Diagnostics", Icons.Default.BugReport),
    DrawerEntry("settings", "Settings", Icons.Default.Settings)
)

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RakibLinuxTheme {
                val app = applicationContext as RakibLinuxApp
                val viewModel: LinuxViewModel = viewModel()
                val navController = rememberNavController()
                val drawerState = rememberDrawerState(DrawerValue.Closed)
                val scope = rememberCoroutineScope()
                val navBackStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = navBackStackEntry?.destination?.route?.substringBefore("?")
                val startDestination =
                    if (app.prefs.onboardingCompleted) "home" else "onboarding"

                ModalNavigationDrawer(
                    drawerState = drawerState,
                    drawerContent = {
                        ModalDrawerSheet {
                            Text(
                                text = "Rakib Linux",
                                modifier = Modifier.padding(16.dp),
                                color = Color.White
                            )
                            for (item in DRAWER_ITEMS) {
                                NavigationDrawerItem(
                                    label = { Text(item.label) },
                                    icon = { Icon(item.icon, contentDescription = item.label) },
                                    selected = currentRoute == item.route,
                                    onClick = {
                                        scope.launch { drawerState.close() }
                                        if (currentRoute != item.route) {
                                            navController.navigate(item.route) {
                                                popUpTo("home") { saveState = true }
                                                launchSingleTop = true
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                ) {
                    Scaffold(
                        topBar = {
                            TopAppBar(
                                title = { Text("Rakib Linux") },
                                navigationIcon = {
                                    IconButton(onClick = {
                                        scope.launch { drawerState.open() }
                                    }) {
                                        Icon(Icons.Default.Menu, contentDescription = "Menu")
                                    }
                                },
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = RlBackground,
                                    titleContentColor = Color.White,
                                    navigationIconContentColor = Color.White
                                )
                            )
                        }
                    ) { padding ->
                        NavHost(
                            navController = navController,
                            startDestination = startDestination,
                            modifier = Modifier.padding(padding)
                        ) {
                            composable("onboarding") {
                                OnboardingScreen(
                                    viewModel,
                                    onDone = {
                                        navController.navigate("home") {
                                            popUpTo("onboarding") { inclusive = true }
                                        }
                                    },
                                    onOpenDiagnostics = { navController.navigate("diagnostics") }
                                )
                            }
                            composable("home") {
                                HomeScreen(
                                    viewModel = viewModel,
                                    onOpenTerminal = { exec ->
                                        val route = if (exec.isNullOrBlank()) "terminal"
                                        else "terminal?exec=${Uri.encode(exec)}"
                                        navController.navigate(route)
                                    },
                                    onOpenGui = { navController.navigate("gui") },
                                    onGoOnboarding = { navController.navigate("onboarding") },
                                    onGoApps = { navController.navigate("apps") },
                                    onGoDiagnostics = { navController.navigate("diagnostics") },
                                    onGoSettings = { navController.navigate("settings") }
                                )
                            }
                            composable(
                                route = "terminal?exec={exec}",
                                arguments = listOf(
                                    navArgument("exec") {
                                        type = NavType.StringType
                                        nullable = true
                                        defaultValue = null
                                    }
                                )
                            ) { backStackEntry ->
                                TerminalScreen(viewModel, backStackEntry.arguments?.getString("exec"))
                            }
                            composable("gui") { GuiScreen(viewModel) }
                            composable("apps") {
                                AppsScreen(
                                    viewModel = viewModel,
                                    onOpenTerminal = { exec ->
                                        val route = if (exec.isNullOrBlank()) "terminal"
                                        else "terminal?exec=${Uri.encode(exec)}"
                                        navController.navigate(route)
                                    },
                                    onOpenGui = { navController.navigate("gui") }
                                )
                            }
                            composable("import") { DebImportScreen(viewModel) }
                            composable("diagnostics") { DiagnosticsScreen(viewModel) }
                            composable("settings") {
                                SettingsScreen(
                                    viewModel,
                                    onOpenDiagnostics = { navController.navigate("diagnostics") }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
