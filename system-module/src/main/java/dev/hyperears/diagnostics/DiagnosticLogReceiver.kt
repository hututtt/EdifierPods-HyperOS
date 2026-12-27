package dev.hyperears.diagnostics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.hyperears.bridge.ModuleContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives key-event log lines broadcast from hooked processes (MiLink,
 * Bluetooth) and appends them to the module's own bounded log file, which the
 * diagnostics export already includes. This keeps card-presentation and
 * noise-mode timing evidence available even when LSPosed detailed logging is
 * disabled and its module log exports empty.
 */
internal class DiagnosticLogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val (component, message, process) = ModuleContract.readDiagnosticLog(intent) ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                AppDiagnosticLog.record(
                    context = context,
                    enabled = true,
                    component = "Hook/$component",
                    message = if (process.isBlank()) message else "[$process] $message",
                )
            } finally {
                pending.finish()
            }
        }
    }
}
