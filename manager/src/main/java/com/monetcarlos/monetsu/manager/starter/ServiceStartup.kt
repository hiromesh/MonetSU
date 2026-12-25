package com.monetcarlos.monetsu.manager.starter

import android.os.IBinder
import android.os.Parcel
import androidx.annotation.StringRes
import com.monetcarlos.monetsu.MonetSU
import com.monetcarlos.monetsu.MonetSUApiConstants
import com.monetcarlos.monetsu.manager.MonetSUSettings
import com.monetcarlos.monetsu.manager.R
import com.monetcarlos.monetsu.manager.application
import com.monetcarlos.monetsu.manager.diagnostics.StartupJournal
import com.monetcarlos.monetsu.manager.diagnostics.StartupJournal.Event
import com.monetcarlos.monetsu.server.ServerConstants
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class StartupIdentity(val rootDropped: Boolean, val pid: Int?, val sessionId: String?)

internal enum class StartMode(val uid: Int) {
    ROOT(0),
    ADB(2000);

    companion object {
        fun connected(): StartMode? {
            val uid = runCatching { if (MonetSU.pingBinder()) MonetSU.getUid() else -1 }.getOrDefault(-1)
            return if (uid == 2000 && readStartupIdentity()?.rootDropped == true) ROOT
            else entries.firstOrNull { it.uid == uid }
        }

        fun readStartupIdentity(binder: IBinder? = MonetSU.getBinder()): StartupIdentity? {
            binder ?: return null
            val request = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                request.writeInterfaceToken(MonetSUApiConstants.BINDER_DESCRIPTOR)
                if (!binder.transact(ServerConstants.BINDER_TRANSACTION_ROOT_DROPPED, request, reply, 0)) return null
                reply.readException()
                val rootDropped = reply.readBoolean()
                val pid = if (reply.dataAvail() >= Int.SIZE_BYTES) reply.readInt().takeIf { it > 0 } else null
                val session = if (reply.dataAvail() > 0) reply.readString() else null
                StartupIdentity(rootDropped, pid, session)
            } catch (_: Exception) {
                null
            } finally {
                reply.recycle()
                request.recycle()
            }
        }
    }
}

internal enum class StartFailure(@param:StringRes val message: Int) {
    ROOT_DENIED(R.string.start_with_root_failed),
    ROOT_DROP_FAILED(R.string.ms_root_drop_failed),
    ROOT_BINDER_BLOCKED(R.string.ms_root_binder_blocked),
    STARTER_FAILED(R.string.ms_diag_starter_failed),
    SERVICE_TIMEOUT(R.string.ms_diag_service_timeout),
    UNKNOWN(R.string.ms_start_failed)
}

internal class StartException(val reason: StartFailure, cause: Exception? = null) : Exception(reason.name, cause)

internal object ServiceStartup {
    private const val SERVICE_READY_TIMEOUT_MS = 18_000L
    private val launchLock = Mutex()

    suspend fun startRoot(replaceRunning: Boolean = false, output: (String) -> Unit = {}): Boolean {
        val atRequest = liveBinder()
        if (launchLock.isLocked) output(application.getString(R.string.ms_waiting_service))
        return launchLock.withLock {
            val before = liveBinder()
            val replace = before != null && before == atRequest && replaceRunning
            if (before != null && !replace) return@withLock false
            try {
                StartupJournal.record(Event.START, "ROOT")
                withContext(Dispatchers.IO) { executeRootStarter(output, replace) }
                StartupJournal.record(Event.WAIT_BINDER, "ROOT")
                output(application.getString(R.string.ms_waiting_service))
                if (!awaitNewBinder(before, replace)) {
                    throw StartException(StartFailure.SERVICE_TIMEOUT)
                }
                StartupJournal.record(Event.CONNECTED, "ROOT")
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = error as? StartException ?: StartException(StartFailure.UNKNOWN, error)
                val technical = failure.cause?.javaClass?.simpleName?.let { " / $it" }.orEmpty()
                StartupJournal.record(Event.FAILED, "ROOT / ${failure.reason.name}$technical")
                throw failure
            }
        }
    }

    private fun executeRootStarter(output: (String) -> Unit, replace: Boolean) {
        output(application.getString(R.string.ms_root_diag_request))
        val shell = try {
            Shell.Builder.create().build()
        } catch (error: Exception) {
            output(application.getString(R.string.ms_root_diag_unavailable, error.javaClass.simpleName))
            throw StartException(StartFailure.ROOT_DENIED, error)
        }
        try {
            if (!shell.isRoot) {
                output(application.getString(R.string.ms_root_diag_denied))
                throw StartException(StartFailure.ROOT_DENIED)
            }
            output(application.getString(R.string.ms_root_diag_authorized))
            val command = buildString {
                append(Starter.internalCommand)
                if (!replace) append(" --if-stopped")
                if (MonetSUSettings.getPreferences().getBoolean(MonetSUSettings.ROOT_DROP_TO_SHELL, false)) {
                    append(" --drop-root-to-shell")
                }
            }
            val stdout = mutableListOf<String>()
            val stderr = mutableListOf<String>()
            val result = shell.newJob().add(command).to(stdout, stderr).exec()
            stdout.forEach(output)
            stderr.forEach(output)
            output(application.getString(R.string.ms_root_diag_exit, result.code))
            if (!result.isSuccess) {
                StartupJournal.record(Event.FAILED, "ROOT / exit=${result.code}")
                throw StartException(when (result.code) {
                    10 -> StartFailure.ROOT_BINDER_BLOCKED
                    11 -> StartFailure.ROOT_DROP_FAILED
                    else -> StartFailure.STARTER_FAILED
                })
            }
        } finally {
            runCatching { shell.close() }
        }
    }

    private fun liveBinder(): IBinder? = MonetSU.getBinder()?.takeIf { it.isBinderAlive }

    private suspend fun awaitNewBinder(previous: IBinder?, replace: Boolean): Boolean =
        withTimeoutOrNull(SERVICE_READY_TIMEOUT_MS) {
            while (true) {
                delay(150)
                val current = liveBinder()
                if (current != null && current != previous && (!replace || StartMode.connected() == StartMode.ROOT)) {
                    return@withTimeoutOrNull true
                }
            }
            false
        } ?: false
}
