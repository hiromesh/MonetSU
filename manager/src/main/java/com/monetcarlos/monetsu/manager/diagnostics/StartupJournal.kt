package com.monetcarlos.monetsu.manager.diagnostics

import android.content.Context
import androidx.annotation.StringRes
import com.monetcarlos.monetsu.RuntimeLog
import com.monetcarlos.monetsu.manager.MonetSUSettings
import com.monetcarlos.monetsu.manager.R
import com.monetcarlos.monetsu.manager.starter.StartFailure
import java.text.SimpleDateFormat
import java.util.Date

internal object StartupJournal {
    private const val KEY = "startup_diagnostic_events"
    private const val LIMIT = 120

    enum class Event(@param:StringRes val message: Int, val level: RuntimeLog.Level = RuntimeLog.Level.INFO) {
        START(R.string.ms_diag_start),
        WAIT_BINDER(R.string.ms_diag_wait_binder),
        CONNECTED(R.string.ms_diag_connected),
        FAILED(R.string.ms_diag_failed, RuntimeLog.Level.ERROR),
        STOP(R.string.ms_diag_stop),
    }

    @Synchronized
    fun record(event: Event, detail: String = "") {
        if (!Diagnostics.isLoggingEnabled()) return
        val prefs = MonetSUSettings.getPreferences()
        val safeDetail = detail.take(96).filter { it.isLetterOrDigit() || it in " /-_:=" }
        val entry = "${System.currentTimeMillis()}\t${event.name}\t$safeDetail"
        val events = retained(prefs.getString(KEY, "").orEmpty(), Diagnostics.retention().cutoff())
            .toList().takeLast(LIMIT - 1)
        prefs.edit().putString(KEY, (events + entry).joinToString("\n")).apply()
    }

    fun snapshot(context: Context): List<RuntimeLog.Entry> {
        if (!Diagnostics.isLoggingEnabled()) return emptyList()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", context.resources.configuration.locales[0])
        return retained(MonetSUSettings.getPreferences().getString(KEY, "").orEmpty(), Diagnostics.retention().cutoff())
            .mapNotNull { line ->
                val fields = line.split('\t', limit = 3)
                val timestamp = fields.firstOrNull()?.toLongOrNull() ?: return@mapNotNull null
                val event = Event.entries.firstOrNull { it.name == fields.getOrNull(1) } ?: return@mapNotNull null
                val detail = fields.getOrNull(2).orEmpty()
                val label = context.getString(event.message)
                val suffix = if (detail.isBlank()) "" else " · " + localize(context, detail)
                RuntimeLog.Entry(timestamp, event.level, "${format.format(Date(timestamp))}  $label$suffix")
            }.toList()
    }

    private fun retained(history: String, cutoff: Long) =
        history.lineSequence().filter { line ->
            line.substringBefore('\t').toLongOrNull()?.let { it >= cutoff } == true
        }

    @Synchronized
    fun prune(cutoff: Long) {
        val prefs = MonetSUSettings.getPreferences()
        val previous = prefs.getString(KEY, "").orEmpty()
        val kept = retained(previous, cutoff).joinToString("\n")
        if (previous != kept) prefs.edit().putString(KEY, kept).apply()
    }

    private fun localize(context: Context, detail: String): String =
        detail.split(" / ").joinToString(" · ") { item ->
            StartFailure.entries.firstOrNull { it.name == item }
                ?.let { context.getString(it.message) } ?: item
        }

    @Synchronized
    fun clear() {
        MonetSUSettings.getPreferences().edit().remove(KEY).apply()
    }
}
