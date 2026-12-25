package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.i18n.uppercaseForDisplay

/** nanoMuse: 周期选择只影响用量；上下文和思考设置始终属于当前模型。 */
@Composable
fun TokenUsageSheet(
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
) {
    val contextWindow = viewModel.currentModelContextWindow
    val maxOutput = viewModel.currentModelMaxOutputTokens
    val thinking = viewModel.thinkingInfo()

    StandardChatSheet(
        title = stringResource(R.string.token_usage_sheet_title),
        onDismiss = onDismiss,
        heightFraction = 0.88f,
    ) {
        io.github.nanomuse.ui.usage.UsageLoader(viewModel, { viewModel.loadSessionTokenStats() }) { stats ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                io.github.nanomuse.ui.usage.UsageDashboard(stats.history, session = true)
                val onText = stringResource(R.string.common_on)
                val offText = stringResource(R.string.common_off)
                val yesText = stringResource(R.string.common_yes)
                val noText = stringResource(R.string.common_no)
                StatSection(title = stringResource(R.string.nm_tokens_context)) {
                    StatRow(stringResource(R.string.token_usage_context_used), formatTokens(stats.history.context))
                    contextWindow?.let { StatRow(stringResource(R.string.token_usage_context_window), formatTokens(it)) }
                    maxOutput?.let { StatRow(stringResource(R.string.token_usage_max_output), formatTokens(it)) }
                }

                thinking?.let { t ->
                    StatSection(title = stringResource(R.string.token_usage_section_thinking)) {
                        StatRow(stringResource(R.string.token_usage_thinking_label), if (t.enabled) onText else offText)
                        if (t.enabled) StatRow(stringResource(R.string.token_usage_thinking_level), t.level)
                        StatRow(stringResource(R.string.token_usage_thinking_supported), if (t.supported) yesText else noText)
                    }
                }

                StatSection(title = stringResource(R.string.token_usage_section_agent_loop)) {
                    StatRow(stringResource(R.string.nm_tokens_loops), stats.loopCount.toString())
                }
            }
        }
    }
}

@Composable
private fun StatSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title.uppercaseForDisplay(),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        content()
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = value,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
    )
}

// iOS formatting: "%.1fM" >= 1M, "%.1fK" >= 1k, raw otherwise.
private fun formatTokens(n: Long): String = when {
    n >= 1_000_000L -> String.format("%.1fM", n / 1_000_000.0)
    n >= 1_000L -> String.format("%.1fK", n / 1_000.0)
    else -> n.toString()
}

private fun formatTokens(n: Int): String = formatTokens(n.toLong())
