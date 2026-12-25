package io.github.nanomuse.ui.muse

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.data.repository.AppIconRepository.Variant
import com.openminis.app.service.DynamicIslandSupport
import com.openminis.app.ui.settings.SettingsSection
import com.openminis.app.ui.settings.SettingsSwitchRow
import io.github.nanomuse.status.NotificationBrand
import io.github.nanomuse.status.TaskNoticePreview
import io.github.nanomuse.status.TaskTimerLayout
import kotlinx.coroutines.CancellationException

/** 点击任意款式立即固定通知图标，恢复跟随后与桌面同步。 */
@Composable
internal fun NotificationIconSection() {
    val context = LocalContext.current
    val saved by NotificationBrand.changes.collectAsState()
    val choice = saved ?: NotificationBrand.choice(context)
    val isLive = usesLiveTimer()
    val showSystemTimer = choice.layout.usesSystemTimer(isLive)
    SettingsSection(
        header = stringResource(R.string.nm_notification_icon),
        footer = stringResource(R.string.nm_notification_icon_hint),
    ) {
        SettingsSwitchRow(
            title = stringResource(R.string.nm_notification_follow_launcher),
            checked = choice.followsLauncher,
            onCheckedChange = { follow -> NotificationBrand.select(context, if (follow) null else choice.variant) },
            showDivider = false,
        )
        NotificationPreview(choice.variant, showSystemTimer)
        NivoIconOptions(choice.variant) { NotificationBrand.select(context, it) }
        SettingsSwitchRow(
            title = stringResource(R.string.nm_notification_system_timer),
            checked = showSystemTimer,
            onCheckedChange = { enabled ->
                val next = if (enabled) TaskTimerLayout.SYSTEM else TaskTimerLayout.RIGHT
                NotificationBrand.setTimerLayout(context, next)
            },
            showDivider = false,
        )
        // 说明使用整行宽度，不受开关行副标题的三行限制。
        Text(
            text = stringResource(R.string.nm_notification_system_timer_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        NotificationPreviewButton()
    }
}

/** 从系统设置返回时重查实时更新权限，不覆盖用户为普通通知选择的计时方式。 */
@Composable
private fun usesLiveTimer(): Boolean {
    val context = LocalContext.current
    val app = (context.applicationContext as? MinisApp)?.takeIf { it.subsystemsReady() } ?: return false
    val enabled by app.backgroundSettingsRepository.dynamicIslandEnabled.collectAsState()
    if (!enabled) return false
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var available by remember(context) { mutableStateOf(false) }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) available = DynamicIslandSupport.isDynamicIslandCapable(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return available
}

/** 只在点击后发送一次示例，退出外观页时同步结束。 */
@Composable
private fun NotificationPreviewButton() {
    val context = LocalContext.current
    var isPreviewing by remember { mutableStateOf(false) }
    if (isPreviewing) {
        LaunchedEffect(context) {
            try {
                TaskNoticePreview.show(context)?.let { context.startActivity(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                Toast.makeText(context, R.string.nm_notification_preview_error, Toast.LENGTH_SHORT).show()
            }
            isPreviewing = false
        }
    }
    TextButton(
        onClick = { isPreviewing = !isPreviewing },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(stringResource(if (isPreviewing) R.string.nm_notification_preview_end else R.string.nm_notification_preview))
    }
}

/** 预览只画在设置卡片里，示例时长固定，切换时不会发出测试通知。 */
@Composable
private fun NotificationPreview(variant: Variant, systemTimer: Boolean) {
    val palette = MaterialTheme.colorScheme
    val isDark = palette.surface.luminance() < 0.5f
    val accent = Color(if (isDark) NotificationBrand.nightAccent(variant) else NotificationBrand.accent(variant))
    Row(
        modifier = Modifier.padding(horizontal = 12.dp).fillMaxWidth()
            .background(palette.surfaceContainer, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Image(
            painter = painterResource(variant.artworkRes),
            contentDescription = stringResource(variant.labelRes),
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)),
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f, fill = false),
                    color = palette.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (systemTimer) Text("01:24", style = MaterialTheme.typography.bodyMedium,
                    color = palette.onSurfaceVariant, maxLines = 1)
            }
            Text(stringResource(R.string.nm_steps_title_thinking), style = MaterialTheme.typography.bodySmall,
                color = palette.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (!systemTimer) {
            Text(
                text = "01:24",
                modifier = Modifier.background(Color(NotificationBrand.clockSurface(variant, isDark)), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
            )
        }
    }
}
