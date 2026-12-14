package com.motionsalt.agent

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.motionsalt.agent.data.ThemeChoice
import com.motionsalt.agent.termux.TermuxHostBridge
import com.motionsalt.agent.termux.TermuxHostState
import com.motionsalt.agent.termux.TermuxResultReceiver
import com.motionsalt.agent.ui.AgentUiState
import com.motionsalt.agent.ui.TermuxLocalHostCard
import com.motionsalt.agent.ui.theme.MsaTheme
import com.motionsalt.core.Pairing
import com.motionsalt.core.Protocol
import com.motionsalt.core.TermuxCommandProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TermuxHostBridgeTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun manifestAndNetworkSecurityAllowLoopbackCleartextOnly() {
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).first { it.isFile }.readText()
        assertTrue(manifest.contains("com.termux.permission.RUN_COMMAND"))
        assertTrue(manifest.contains("""<package android:name="com.termux""""))
        assertTrue(manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))
        assertTrue(manifest.contains("""android:usesCleartextTraffic="false""""))

        val nsc = listOf(
            File("src/main/res/xml/network_security_config.xml"),
            File("app/src/main/res/xml/network_security_config.xml"),
        ).first { it.isFile }.readText()
        assertTrue(nsc.contains("""<base-config cleartextTrafficPermitted="false""""))
        assertTrue(nsc.contains("127.0.0.1"))
        assertTrue(nsc.contains("localhost"))
    }

    @Test
    fun buildRunCommandIntentAndResultReceiverRoundTrip() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val received = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val bridge = TermuxHostBridge(
            app = ctx,
            scope = scope,
            onPairingCode = { received += it },
            onError = { errors += it },
        )
        try {
            val pi = PendingIntent.getBroadcast(
                ctx,
                1,
                Intent(ctx, TermuxResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            val intent = bridge.buildRunCommandIntent(update = false, pendingIntent = pi)
            assertEquals(TermuxCommandProtocol.TERMUX_RUN_COMMAND_ACTION, intent.action)
            assertEquals(TermuxCommandProtocol.TERMUX_PACKAGE, intent.component?.packageName)
            assertEquals(TermuxCommandProtocol.TERMUX_RUN_COMMAND_SERVICE, intent.component?.className)
            assertEquals(TermuxCommandProtocol.TERMUX_BASH_PATH, intent.getStringExtra(TermuxCommandProtocol.EXTRA_COMMAND_PATH))
            assertTrue(intent.getBooleanExtra(TermuxCommandProtocol.EXTRA_BACKGROUND, false))

            val expectedCode = Protocol.encode(Pairing("http://127.0.0.1:45123", "tok_abc123", "termux-1122"))
            val resultBundle = Bundle().apply {
                putString("stdout", "$expectedCode\n")
                putString("stderr", "")
                putInt("exitCode", 0)
                putInt("err", 0)
            }
            val cbIntent = Intent(ctx, TermuxResultReceiver::class.java).putExtra("result", resultBundle)
            TermuxResultReceiver().onReceive(ctx, cbIntent)
            assertEquals(listOf(expectedCode), received)
            assertTrue(errors.isEmpty())

            val failBundle = Bundle().apply {
                putString("stdout", "")
                putString("stderr", "allow-external-apps = false")
                putInt("exitCode", 1)
                putInt("err", 1)
                putString("errmsg", "External apps disabled")
            }
            TermuxResultReceiver().onReceive(ctx, Intent(ctx, TermuxResultReceiver::class.java).putExtra("result", failBundle))
            assertEquals(1, errors.size)
            assertTrue(errors[0].contains("External apps disabled"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun termuxLocalHostCardInvokesActions() {
        var starts = 0
        var updates = 0
        var copies = 0
        var opens = 0
        rule.setContent {
            MsaTheme(choice = ThemeChoice.Dark) {
                TermuxLocalHostCard(
                    ui = AgentUiState(
                        termux = TermuxHostState(termuxInstalled = true, hasRunPermission = true),
                    ),
                    onStartTermux = { starts++ },
                    onUpdateTermux = { updates++ },
                    onCopySetup = { copies++ },
                    onOpenTermux = { opens++ },
                    onDisconnectLocal = {},
                )
            }
        }
        rule.onNodeWithText("Termux Local Host").assertIsDisplayed()
        rule.onNodeWithText(" Start in Termux").performClick()
        rule.onNodeWithText(" Copy setup").performClick()
        rule.onNodeWithText(" Open Termux").performClick()
        rule.onNodeWithText(" Update Termux host").performClick()
        rule.runOnIdle {
            assertEquals(1, starts)
            assertEquals(1, copies)
            assertEquals(1, opens)
            assertEquals(1, updates)
        }
    }
}
