package org.dbacenso.field.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import org.dbacenso.field.di.AppContainer
import org.dbacenso.field.domain.model.QrActivationPayload
import org.dbacenso.field.ui.capture.QuickCaptureScreen
import org.dbacenso.field.ui.capture.QuickCaptureViewModel
import org.dbacenso.field.ui.map.FieldMapScreen
import org.dbacenso.field.ui.map.FieldMapViewModel
import org.dbacenso.field.ui.packages.PackagesScreen
import org.dbacenso.field.ui.packages.PackagesViewModel
import org.dbacenso.field.ui.registration.RegistrationScreen
import org.dbacenso.field.ui.registration.RegistrationViewModel
import org.dbacenso.field.ui.session.SessionSummaryScreen
import org.dbacenso.field.ui.session.SessionSummaryViewModel

object Routes {
    const val REGISTRATION = "registration"
    const val PACKAGES = "packages"
    const val FIELD_MAP = "field_map/{sessionId}?notice={notice}"
    const val SESSION_SUMMARY = "session_summary/{sessionId}"
    const val QUICK_CAPTURE =
        "quick_capture/{sessionId}/{templateId}?lat={lat}&lon={lon}&obsLat={obsLat}&obsLon={obsLon}&acc={acc}"

    fun fieldMap(sessionId: String, notice: String = ""): String =
        if (notice.isBlank()) "field_map/$sessionId" else "field_map/$sessionId?notice=${Uri.encode(notice)}"
    fun sessionSummary(sessionId: String): String = "session_summary/$sessionId"

    fun quickCapture(
        sessionId: String,
        templateId: String,
        lat: Double,
        lon: Double,
        obsLat: Double?,
        obsLon: Double?,
        acc: Float?,
    ): String {
        val oLat = obsLat?.toString() ?: ""
        val oLon = obsLon?.toString() ?: ""
        val accStr = acc?.toString() ?: ""
        return "quick_capture/$sessionId/$templateId?lat=$lat&lon=$lon&obsLat=$oLat&obsLon=$oLon&acc=$accStr"
    }
}

@Composable
fun AppNavHost(
    container: AppContainer,
    deepLinkPayload: QrActivationPayload?,
    onDeepLinkConsumed: () -> Unit = {},
) {
    val navController = rememberNavController()
    val startDestination = if (container.authRepository.isRegistered()) {
        Routes.PACKAGES
    } else {
        Routes.REGISTRATION
    }

    LaunchedEffect(deepLinkPayload) {
        if (deepLinkPayload != null && navController.currentDestination?.route != Routes.REGISTRATION) {
            navController.navigate(Routes.REGISTRATION) {
                launchSingleTop = true
            }
        }
    }

    NavHost(navController = navController, startDestination = startDestination) {
        composable(Routes.REGISTRATION) {
            val vm: RegistrationViewModel = viewModel(
                factory = RegistrationViewModel.Factory(container.authRepository, deepLinkPayload),
            )
            LaunchedEffect(deepLinkPayload) {
                if (deepLinkPayload != null) {
                    vm.applyDeepLinkPayload(deepLinkPayload)
                    onDeepLinkConsumed()
                }
            }
            RegistrationScreen(
                viewModel = vm,
                onRegistered = {
                    container.syncScheduler.ensurePeriodicSync()
                    navController.navigate(Routes.PACKAGES) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onCancel = if (navController.previousBackStackEntry != null && container.authRepository.isRegistered()) {
                    { navController.popBackStack() }
                } else {
                    null
                },
            )
        }

        composable(Routes.PACKAGES) {
            val vm: PackagesViewModel = viewModel(
                factory = PackagesViewModel.Factory(
                    container.authRepository,
                    container.packageRepository,
                    container.surveyRepository,
                ),
            )
            PackagesScreen(
                viewModel = vm,
                onOpenSession = { sessionId ->
                    navController.navigate(Routes.fieldMap(sessionId))
                },
                onOpenQrScanner = {
                    navController.navigate(Routes.REGISTRATION) {
                        launchSingleTop = true
                    }
                },
                onDeviceRevoked = {
                    navController.navigate(Routes.REGISTRATION) {
                        popUpTo(Routes.PACKAGES) { inclusive = true }
                    }
                },
            )
        }

        composable(
            route = Routes.FIELD_MAP,
            arguments = listOf(
                navArgument("sessionId") { type = NavType.StringType },
                navArgument("notice") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { entry ->
            val sessionId = entry.arguments?.getString("sessionId").orEmpty()
            val notice = entry.arguments?.getString("notice")?.takeIf { it.isNotBlank() }
            val vm: FieldMapViewModel = viewModel(
                factory = FieldMapViewModel.Factory(
                    sessionId = sessionId,
                    packageRepository = container.packageRepository,
                    surveyRepository = container.surveyRepository,
                ),
            )
            FieldMapScreen(
                viewModel = vm,
                initialNotice = notice,
                onBack = { navController.popBackStack() },
                onOpenQuickCapture = { sid, tid, lat, lon, oLat, oLon, acc ->
                    navController.navigate(Routes.quickCapture(sid, tid, lat, lon, oLat, oLon, acc))
                },
                onSessionCompleted = { completedSessionId ->
                    navController.navigate(Routes.sessionSummary(completedSessionId)) {
                        popUpTo(Routes.PACKAGES) { inclusive = false }
                    }
                },
                onSwitchSession = { newSessionId, newSectorName ->
                    navController.navigate(
                        Routes.fieldMap(newSessionId, "Recorrido adaptado a: $newSectorName"),
                    ) {
                        popUpTo(Routes.PACKAGES) { inclusive = false }
                    }
                },
            )
        }

        composable(
            route = Routes.SESSION_SUMMARY,
            arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
        ) { entry ->
            val sessionId = entry.arguments?.getString("sessionId").orEmpty()
            val vm: SessionSummaryViewModel = viewModel(
                factory = SessionSummaryViewModel.Factory(
                    sessionId = sessionId,
                    surveyRepository = container.surveyRepository,
                ),
            )
            SessionSummaryScreen(
                viewModel = vm,
                onDone = {
                    navController.popBackStack(Routes.PACKAGES, inclusive = false)
                },
            )
        }

        composable(
            route = Routes.QUICK_CAPTURE,
            arguments = listOf(
                navArgument("sessionId") { type = NavType.StringType },
                navArgument("templateId") { type = NavType.StringType },
                navArgument("lat") { type = NavType.StringType },
                navArgument("lon") { type = NavType.StringType },
                navArgument("obsLat") { type = NavType.StringType; defaultValue = "" },
                navArgument("obsLon") { type = NavType.StringType; defaultValue = "" },
                navArgument("acc") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { entry ->
            val args = entry.arguments!!
            val vm: QuickCaptureViewModel = viewModel(
                factory = QuickCaptureViewModel.Factory(
                    sessionId = args.getString("sessionId").orEmpty(),
                    templateId = args.getString("templateId").orEmpty(),
                    lat = args.getString("lat")?.toDoubleOrNull() ?: 0.0,
                    lon = args.getString("lon")?.toDoubleOrNull() ?: 0.0,
                    observerLat = args.getString("obsLat")?.toDoubleOrNull(),
                    observerLon = args.getString("obsLon")?.toDoubleOrNull(),
                    accuracyMeters = args.getString("acc")?.toFloatOrNull(),
                    packageRepository = container.packageRepository,
                    surveyRepository = container.surveyRepository,
                    stateMachine = container.surveyStateMachine,
                ),
            )
            QuickCaptureScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() },
                onSaved = { navController.popBackStack() },
            )
        }
    }
}
