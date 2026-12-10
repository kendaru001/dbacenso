package org.dbacenso.field.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.dbacenso.field.BuildConfig
import org.dbacenso.field.DbaCensoApp
import org.dbacenso.field.domain.model.QrActivationPayload
import org.dbacenso.field.domain.model.QrTokenPayloadParser
import org.dbacenso.field.domain.model.ServerUrlValidator
import org.dbacenso.field.ui.navigation.AppNavHost
import org.dbacenso.field.ui.theme.FieldHighContrastTheme
import org.dbacenso.field.ui.theme.FieldThemeController
import org.dbacenso.field.ui.theme.LocalFieldThemeController

class MainActivity : ComponentActivity() {
    private var deepLinkPayload by mutableStateOf<QrActivationPayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deepLinkPayload = extractPayloadFromIntent(intent)

        val container = (application as DbaCensoApp).container
        if (container.authRepository.isRegistered()) {
            container.syncScheduler.ensurePeriodicSync()
        }

        var isNightOled by mutableStateOf(container.credentialsStore.isNightOledMode())

        setContent {
            val controller = FieldThemeController(
                isNightOled = isNightOled,
                toggle = {
                    val next = !isNightOled
                    isNightOled = next
                    container.credentialsStore.setNightOledMode(next)
                },
            )
            CompositionLocalProvider(LocalFieldThemeController provides controller) {
                FieldHighContrastTheme(isNightOled = isNightOled) {
                    AppNavHost(
                        container = container,
                        deepLinkPayload = deepLinkPayload,
                        onDeepLinkConsumed = { deepLinkPayload = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractPayloadFromIntent(intent)?.let { payload ->
            deepLinkPayload = payload
        }
    }

    private fun extractPayloadFromIntent(intent: Intent?): QrActivationPayload? {
        val data = intent?.data ?: return null
        if (!data.scheme.equals("censo", ignoreCase = true) || !data.host.equals("reg", ignoreCase = true)) {
            return null
        }
        val parsed = QrTokenPayloadParser.parse(data.toString()) ?: return null
        val safeApi = parsed.apiUrl?.takeIf { ServerUrlValidator.validate(it, BuildConfig.DEBUG) == null }
        return parsed.copy(apiUrl = safeApi)
    }
}
