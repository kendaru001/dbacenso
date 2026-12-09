package org.dbacenso.field.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.dbacenso.field.DbaCensoApp
import org.dbacenso.field.ui.navigation.AppNavHost
import org.dbacenso.field.ui.theme.FieldHighContrastTheme
import org.dbacenso.field.ui.theme.FieldThemeController
import org.dbacenso.field.ui.theme.LocalFieldThemeController

class MainActivity : ComponentActivity() {
    private var deepLinkToken by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deepLinkToken = extractTokenFromIntent(intent)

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
                        deepLinkToken = deepLinkToken,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractTokenFromIntent(intent)?.let { token ->
            deepLinkToken = token
        }
    }

    private fun extractTokenFromIntent(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (!"censo".equals(data.scheme, ignoreCase = true) || !"reg".equals(data.host, ignoreCase = true)) {
            return null
        }
        val queryToken = data.getQueryParameter("token")
        if (!queryToken.isNullOrBlank()) {
            return queryToken.trim()
        }
        return data.path?.trim('/')?.takeIf { it.isNotBlank() }
    }
}
