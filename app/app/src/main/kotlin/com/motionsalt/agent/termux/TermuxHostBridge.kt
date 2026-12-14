package com.motionsalt.agent.termux

import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.motionsalt.core.TermuxCommandProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

data class TermuxHostState(
    val termuxInstalled: Boolean = false,
    val hasRunPermission: Boolean = false,
    val launching: Boolean = false,
    val statusText: String = "",
    val errorText: String? = null,
)

class TermuxHostBridge(
    private val app: Application,
    private val scope: CoroutineScope,
    private val onPairingCode: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onNote: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(TermuxHostState())
    val state: StateFlow<TermuxHostState> = _state.asStateFlow()
    private val reqIds = AtomicInteger(100)
    private var timeoutJob: Job? = null

    init {
        TermuxResultBus.setListener { bundle -> handleResultBundle(bundle) }
        refreshEnvironment()
    }

    fun refreshEnvironment() {
        val installed = isPackageInstalled(TermuxCommandProtocol.TERMUX_PACKAGE)
        val permitted = ContextCompat.checkSelfPermission(
            app,
            TermuxCommandProtocol.TERMUX_RUN_COMMAND_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        _state.update {
            it.copy(termuxInstalled = installed, hasRunPermission = permitted)
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            app.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(pkg, 0)
        }
        true
    }.getOrDefault(false)

    fun buildRunCommandIntent(update: Boolean = false, pendingIntent: PendingIntent): Intent =
        Intent().apply {
            setClassName(
                TermuxCommandProtocol.TERMUX_PACKAGE,
                TermuxCommandProtocol.TERMUX_RUN_COMMAND_SERVICE,
            )
            action = TermuxCommandProtocol.TERMUX_RUN_COMMAND_ACTION
            putExtra(TermuxCommandProtocol.EXTRA_COMMAND_PATH, TermuxCommandProtocol.TERMUX_BASH_PATH)
            putExtra(TermuxCommandProtocol.EXTRA_ARGUMENTS, arrayOf("-lc", TermuxCommandProtocol.buildRunHostScript(update)))
            putExtra(TermuxCommandProtocol.EXTRA_WORKDIR, TermuxCommandProtocol.TERMUX_HOME_DIR)
            putExtra(TermuxCommandProtocol.EXTRA_BACKGROUND, true)
            putExtra(TermuxCommandProtocol.EXTRA_SESSION_ACTION, "0")
            putExtra(TermuxCommandProtocol.EXTRA_PENDING_INTENT, pendingIntent)
        }

    fun startHost(update: Boolean = false): Boolean {
        refreshEnvironment()
        val snap = _state.value
        if (!snap.termuxInstalled) {
            val msg = "Termux (com.termux) is not installed. Install Termux from F-Droid or GitHub Releases, then run the setup command."
            _state.update { it.copy(launching = false, errorText = msg, statusText = "") }
            onError(msg)
            return false
        }
        if (!snap.hasRunPermission) {
            val msg = "Grant Termux Run Command permission, or run the setup command directly in Termux."
            _state.update { it.copy(launching = false, errorText = msg, statusText = "") }
            onError(msg)
            return false
        }

        val cbIntent = Intent(app, TermuxResultReceiver::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        val pending = PendingIntent.getBroadcast(app, reqIds.incrementAndGet(), cbIntent, flags)
        val svcIntent = buildRunCommandIntent(update = update, pendingIntent = pending)

        _state.update {
            it.copy(
                launching = true,
                statusText = if (update) "Updating wallentx/antigravity-cli-termux in Termux..." else "Starting Termux local host...",
                errorText = null,
            )
        }
        onNote("termux: invoking RunCommandService (update=$update)")

        return try {
            val started: ComponentName? = app.startService(svcIntent)
            if (started == null) {
                throw IllegalStateException("Termux RunCommandService was not found.")
            }
            armTimeout(update)
            true
        } catch (t: Throwable) {
            timeoutJob?.cancel()
            val detail = t.message ?: t::class.java.simpleName
            val msg = "Could not start Termux in the background ($detail). Open Termux and run the setup command once, or disable battery restrictions for Termux."
            onNote("termux: startService failed: $detail")
            _state.update { it.copy(launching = false, statusText = "", errorText = msg) }
            onError(msg)
            false
        }
    }

    private fun armTimeout(update: Boolean) {
        timeoutJob?.cancel()
        val waitMs = if (update) 90_000L else 35_000L
        timeoutJob = scope.launch {
            delay(waitMs)
            if (_state.value.launching) {
                val msg = "Termux did not reply yet. Make sure allow-external-apps = true is enabled in ~/.termux/termux.properties (the setup command sets this automatically), then try again."
                onNote("termux: RunCommand timed out after ${waitMs / 1000}s")
                _state.update { it.copy(launching = false, statusText = "", errorText = msg) }
                onError(msg)
            }
        }
    }

    fun handleResultBundle(bundle: Bundle?) {
        timeoutJob?.cancel()
        if (bundle == null) {
            val msg = "Termux returned an empty result. Run the setup command in Termux first."
            _state.update { it.copy(launching = false, statusText = "", errorText = msg) }
            onError(msg)
            return
        }
        val stdout = bundle.getString("stdout").orEmpty()
        val stderr = bundle.getString("stderr").orEmpty()
        val exitCode = bundle.getInt("exitCode", -1)
        val errCode = bundle.getInt("err", 0)
        val errMsg = bundle.getString("errmsg")
        val outcome = TermuxCommandProtocol.parseRunResult(
            exitCode = exitCode,
            stdout = stdout,
            stderr = stderr,
            errCode = errCode,
            errMsg = errMsg,
        )
        if (outcome.code != null) {
            onNote("termux: RunCommand returned pairing code")
            _state.update { it.copy(launching = false, statusText = "Termux host ready", errorText = null) }
            onPairingCode(outcome.code!!)
        } else {
            val msg = outcome.errorMessage ?: "Termux host failed to start."
            onNote("termux: RunCommand failed: $msg")
            _state.update { it.copy(launching = false, statusText = "", errorText = msg) }
            onError(msg)
        }
    }

    fun openTermuxApp(): Boolean {
        val launch = app.packageManager.getLaunchIntentForPackage(TermuxCommandProtocol.TERMUX_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return false
        return runCatching {
            app.startActivity(launch)
            true
        }.getOrDefault(false)
    }

    fun clearStatus() {
        timeoutJob?.cancel()
        _state.update { it.copy(launching = false, statusText = "", errorText = null) }
    }
}
