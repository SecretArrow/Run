package com.advancedvirtualspace.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.advancedvirtualspace.ui.screens.backup.BackupCenterScreen
import com.advancedvirtualspace.ui.screens.dashboard.DashboardScreen
import com.advancedvirtualspace.ui.screens.diagnostics.DiagnosticsScreen
import com.advancedvirtualspace.ui.screens.instance.InstanceManagerScreen
import com.advancedvirtualspace.ui.screens.library.ApplicationLibraryScreen
import com.advancedvirtualspace.ui.screens.performance.PerformanceCenterScreen
import com.advancedvirtualspace.ui.screens.settings.VirtualizationSettingsScreen

sealed class Screen(val route: String) {
    data object Dashboard : Screen("dashboard")
    data object Library : Screen("library")
    data object InstanceManager : Screen("instance_manager/{appId}") {
        fun createRoute(appId: String) = "instance_manager/$appId"
    }
    data object Settings : Screen("settings")
    data object Backup : Screen("backup")
    data object Performance : Screen("performance")
    data object Diagnostics : Screen("diagnostics")
}

@Composable
fun AppNavigation(
    navController: NavHostController = rememberNavController()
) {
    NavHost(
        navController = navController,
        startDestination = Screen.Dashboard.route
    ) {
        composable(Screen.Dashboard.route) {
            DashboardScreen(
                onNavigateToLibrary = { navController.navigate(Screen.Library.route) },
                onNavigateToInstance = { appId ->
                    navController.navigate(Screen.InstanceManager.createRoute(appId))
                },
                onNavigateToSettings = { navController.navigate(Screen.Settings.route) },
                onNavigateToBackup = { navController.navigate(Screen.Backup.route) },
                onNavigateToPerformance = { navController.navigate(Screen.Performance.route) },
                onNavigateToDiagnostics = { navController.navigate(Screen.Diagnostics.route) }
            )
        }

        composable(Screen.Library.route) {
            ApplicationLibraryScreen(
                onAppSelected = { appId ->
                    navController.navigate(Screen.InstanceManager.createRoute(appId))
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Screen.InstanceManager.route,
            arguments = listOf(navArgument("appId") { type = NavType.StringType })
        ) { backStackEntry ->
            val appId = backStackEntry.arguments?.getString("appId").orEmpty()
            InstanceManagerScreen(
                appId = appId,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Settings.route) {
            VirtualizationSettingsScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Backup.route) {
            BackupCenterScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Performance.route) {
            PerformanceCenterScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable(Screen.Diagnostics.route) {
            DiagnosticsScreen(
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
}
