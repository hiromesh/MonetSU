package com.monetcarlos.monetsu.manager.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monetcarlos.monetsu.manager.*
import com.monetcarlos.monetsu.manager.R
import kotlinx.coroutines.CoroutineScope

internal class ToolsPanels(private val context: LocalizedActivity, scope: CoroutineScope) {
    private val terminal = ShellSession(scope)
    private var command by mutableStateOf("")

    @Composable
    fun Terminal(shellAvailable: Boolean) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!shellAvailable) Label(stringResource(R.string.ms_tools_need_adb), 14, muted())
            Block {
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Label(stringResource(R.string.ms_tools_command), 16, weight = FontWeight.SemiBold)
                    BasicTextField(
                        value = command,
                        onValueChange = { command = it.take(8192) },
                        modifier = Modifier.fillMaxWidth().background(canvasColor(), RoundedCornerShape(13.dp)).padding(12.dp),
                        textStyle = TextStyle(color = ink(), fontSize = 15.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(accent()),
                        minLines = 2,
                        maxLines = 5,
                    )
                    FilterOptions(listOf("id", "dumpsys battery"), command, { it }) { command = it }
                    if (terminal.active) {
                        Action(stringResource(R.string.ms_stop), Modifier.fillMaxWidth(), danger = true, click = terminal::stop)
                    } else if (shellAvailable && command.isNotBlank()) {
                        Action(stringResource(R.string.ms_tools_run), Modifier.fillMaxWidth(), primary = true) {
                            if (!terminal.start(command)) {
                                Toast.makeText(context, R.string.ms_tools_need_adb, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
            OutputPanel(terminal)
        }
    }

    @Composable
    private fun OutputPanel(session: ShellSession) {
        Block {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(stringResource(R.string.ms_tools_output), 16, weight = FontWeight.SemiBold)
                when {
                    session.active -> Label(stringResource(R.string.ms_tools_running), 14, muted())
                    session.failed -> Label(stringResource(R.string.ms_tools_run_failed), 14, muted())
                    session.stopped -> Label(stringResource(R.string.ms_tools_ended), 14, muted())
                    else -> session.result?.let { result ->
                        if (result.output.isNotEmpty()) ConsoleText(result.output, 240)
                        val code = result.exitCode
                        val status = when {
                            code != null -> stringResource(R.string.ms_tools_exit, code)
                            result.completed -> stringResource(R.string.ms_tools_completed)
                            else -> stringResource(R.string.ms_tools_timeout)
                        }
                        Label(status, 13, muted())
                        if (result.truncated) Label(stringResource(R.string.ms_tools_truncated), 13, muted())
                        if (result.output.isNotEmpty()) {
                            Action(stringResource(R.string.ms_tools_copy), Modifier.fillMaxWidth()) {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("MonetSU", result.output))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsoleText(value: String, height: Int) {
    BasicText(
        value,
        Modifier.fillMaxWidth().heightIn(max = height.dp)
            .background(canvasColor(), RoundedCornerShape(12.dp))
            .verticalScroll(rememberScrollState()).padding(10.dp),
        style = TextStyle(color = ink(), fontSize = 13.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace),
    )
}
