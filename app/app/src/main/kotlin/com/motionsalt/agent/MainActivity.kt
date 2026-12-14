package com.motionsalt.agent

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import com.motionsalt.agent.ui.AgentViewModel
import com.motionsalt.agent.ui.AppRoot
import com.motionsalt.agent.ui.AppRoute
import com.motionsalt.core.AlertTarget
import com.motionsalt.core.TermuxCommandProtocol
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val vm: AgentViewModel by viewModels()

    private var webFileResult: ((Array<Uri>?) -> Unit)? = null
    private var pendingExportPath: String? = null
    private var pendingTermuxUpdate: Boolean = false

    private val webDocumentPicker = activityResultRegistry.register(
        "colab-documents-${UUID.randomUUID()}",
        this,
        ActivityResultContracts.StartActivityForResult(),
    ) { response ->
        val finish = webFileResult
        webFileResult = null
        val data = response.data
        val files = if (response.resultCode == Activity.RESULT_OK && data != null) {
            val clip = data.clipData
            val all = if (clip != null) {
                (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            } else {
                listOfNotNull(data.data)
            }
            all.distinct().filter(::canReadPickerUri).toTypedArray().takeIf { it.isNotEmpty() }
        } else {
            null
        }
        finish?.invoke(files)
    }

    private val chatAttachmentPicker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            if (vm.ui.value.route == AppRoute.Terminal) {
                vm.uploadTerminalAttachments(uris)
            } else {
                vm.addAttachments(uris)
            }
        }
    }

    private val termuxPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        vm.refreshTermuxEnvironment()
        if (granted) {
            vm.startTermuxHost(update = pendingTermuxUpdate)
        } else {
            vm.onTermuxPermissionDenied()
        }
    }

    private val exportSafLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { destUri ->
        val relPath = pendingExportPath
        pendingExportPath = null
        if (destUri != null && relPath != null) {
            val out = runCatching { contentResolver.openOutputStream(destUri) }.getOrNull()
            if (out != null) {
                val cb: (Boolean, String) -> Unit = { _, msg ->
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
                if (vm.ui.value.route == AppRoute.Terminal) {
                    vm.downloadTerminalFileTo(relPath, out, cb)
                } else {
                    vm.saveWorkspaceFileToStream(relPath, out, cb)
                }
            }
        }
    }

    private val launchColabPicker: (Intent, (Array<Uri>?) -> Unit) -> Boolean = { intent, finish ->
        if (webFileResult != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            false
        } else {
            webFileResult = finish
            try {
                webDocumentPicker.launch(intent)
                true
            } catch (_: ActivityNotFoundException) {
                webFileResult = null
                false
            } catch (_: SecurityException) {
                webFileResult = null
                false
            }
        }
    }

    private fun canReadPickerUri(uri: Uri): Boolean {
        val authority = uri.authority ?: return false
        return uri.scheme == "content" &&
            packageManager.resolveContentProvider(authority, 0)?.packageName != packageName &&
            checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        vm.colabHost.filePickerLauncher = launchColabPicker
        enableEdgeToEdge()
        handleIntent(intent)
        setContent {
            AppRoot(
                vm = vm,
                onPickAttachments = { chatAttachmentPicker.launch(arrayOf("*/*")) },
                onOpenLoginUrl = { url ->
                    runCatching {
                        CustomTabsIntent.Builder().build().launchUrl(this, Uri.parse(url))
                    }.onFailure {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    }
                },
                onRequestStartTermux = { update ->
                    vm.refreshTermuxEnvironment()
                    val perm = TermuxCommandProtocol.TERMUX_RUN_COMMAND_PERMISSION
                    val hasPerm = ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
                    if (vm.ui.value.termux.termuxInstalled && !hasPerm) {
                        pendingTermuxUpdate = update
                        termuxPermissionLauncher.launch(perm)
                    } else {
                        vm.startTermuxHost(update = update)
                    }
                },
                onExportFile = { relPath ->
                    pendingExportPath = relPath
                    val entry = vm.ui.value.terminalFiles.firstOrNull { it.path == relPath }
                    val base = relPath.substringAfterLast('/')
                    val suggested = if (entry?.isDir == true && !base.endsWith(".zip")) "$base.zip" else base
                    exportSafLauncher.launch(suggested)
                },
                onDarkBars = { lightBars ->
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = lightBars
                        isAppearanceLightNavigationBars = lightBars
                    }
                },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshTermuxEnvironment()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        if (vm.colabHost.filePickerLauncher === launchColabPicker) {
            vm.colabHost.filePickerLauncher = null
        }
        val finish = webFileResult
        webFileResult = null
        finish?.invoke(null)
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val incoming = intent.dataString
        if (incoming != null && intent.data?.scheme == "motionsalt-agent") {
            vm.colabHost.hideBrowser()
            vm.connectWithCode(incoming)
            return
        }
        val target = AlertTarget.decode(intent.getStringExtra(SessionService.EXTRA_ALERT_TARGET))
        if (target == AlertTarget.ColabHost) {
            vm.colabHost.showBrowser()
        }
    }
}
