// Modified for MonetSU by MonetCarlos. See NOTICE.
package com.monetcarlos.monetsu.manager.starter

import android.os.Bundle
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.monetcarlos.monetsu.manager.*
import com.monetcarlos.monetsu.manager.AppConstants.EXTRA
import com.monetcarlos.monetsu.manager.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import rikka.lifecycle.viewModels

class StarterActivity : SubpageActivity() {

    private val viewModel by viewModels {
        StarterViewModel(intent.getBooleanExtra(EXTRA_REPLACE_RUNNING, false))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showSubpage {
            val state by viewModel.state.collectAsState()
            var showDetails by remember { mutableStateOf(false) }
            LaunchedEffect(state.started) {
                if (state.started) {
                    delay(1500)
                    if (!isFinishing) finish()
                }
            }
            Page(stringResource(R.string.ms_start_service), ::returnToParent) {
                val failure = state.error
                val status = when {
                    state.started -> R.string.ms_running
                    failure != null -> R.string.ms_start_error_status
                    else -> R.string.ms_connecting
                }
                Block {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Label(stringResource(R.string.ms_root_start), 14, muted())
                        Label(stringResource(status), 23, weight = FontWeight.Bold)
                        if (state.started) Label(stringResource(R.string.ms_started), 14, muted())
                        if (failure != null) Label(stringResource(failure), 15, muted())
                    }
                }
                Block {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (failure != null) {
                            Action(stringResource(R.string.notification_adb_pairing_retry), Modifier.fillMaxWidth(), true) {
                                showDetails = false
                                viewModel.start()
                            }
                        }
                        if (state.report.isNotBlank()) {
                            if (failure != null) {
                                val label = if (showDetails) R.string.ms_hide_details else R.string.ms_details
                                Action(stringResource(label), Modifier.fillMaxWidth()) { showDetails = !showDetails }
                            }
                            if (failure == null || showDetails) {
                                BasicText(
                                    state.report,
                                    style = TextStyle(color = muted(), fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
                                )
                            }
                        }
                        Action(stringResource(R.string.ms_return_home), Modifier.fillMaxWidth(), failure == null) {
                            returnToParent()
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_REPLACE_RUNNING = "$EXTRA.REPLACE_RUNNING"
    }
}

private data class StartScreen(
    val report: String = "",
    @param:StringRes val error: Int? = null,
    val started: Boolean = false,
)

private class StarterViewModel(private val replaceRunning: Boolean) : ViewModel() {
    private val output = MutableStateFlow(StartScreen())
    val state = output.asStateFlow()
    private var startup: Job? = null

    init {
        start()
    }

    fun start() {
        if (startup?.isActive == true) return
        output.value = StartScreen()
        startup = viewModelScope.launch {
            try {
                ServiceStartup.startRoot(replaceRunning) { line ->
                    output.update {
                        it.copy(report = (it.report + "\n" + line.trimEnd()).takeLast(12_000).trimStart())
                    }
                }
                output.update { it.copy(started = true) }
            } catch (error: StartException) {
                output.update { it.copy(error = error.reason.message) }
            }
        }
    }
}
