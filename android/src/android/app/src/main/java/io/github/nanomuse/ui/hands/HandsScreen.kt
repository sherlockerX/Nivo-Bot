package io.github.nanomuse.ui.hands

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.offload.ShizukuManager
import com.openminis.app.ui.settings.SettingsRow
import com.openminis.app.ui.settings.SettingsScaffold
import com.openminis.app.ui.settings.SettingsSection
import com.openminis.app.ui.settings.SettingsSwitchRow
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hands.vscreen.ScreenPreferences
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val ROUTE_HANDS = "nanomuse/hands"

/** 原Hands页集中管理副屏授权、当前任务和既有屏幕模型选择。 */
@Composable
fun HandsScreen(onBack: () -> Unit, onOpenProviders: () -> Unit, onOpenHandsModel: () -> Unit = onOpenProviders) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = (context.applicationContext as? MinisApp)?.providerRepositoryOrNull
    val config = repo?.config?.collectAsState()?.value
    val enabled by remember(context) { Hands.enabledFlow(context) }.collectAsState(initial = Hands.enabled(context))
    val shizuku by ShizukuManager.snapshot.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var isUpdating by remember { mutableStateOf(false) }
    var isChoosingApps by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val owner = LocalLifecycleOwner.current

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                tick++
                scope.launch { withContext(Dispatchers.IO) { runCatching { ShizukuManager.refresh() } } }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val readiness = remember(tick, config, shizuku, enabled) { Hands.readiness(context) }
    val visionEntries = remember(config) { Hands.visionEntries(context) }
    val allowed = remember(tick) { ScreenPreferences.allowedPackages(context) }
    val disclosure = remember(tick) { ScreenPreferences.isDisclosureAccepted(context) }

    fun updatePreference(change: () -> Unit) {
        if (isUpdating) return
        scope.launch {
            isUpdating = true
            error = null
            try { withContext(Dispatchers.IO) { change() }; tick++ }
            catch (problem: Exception) {
                if (problem is CancellationException) throw problem
                error = problem.message ?: problem.javaClass.simpleName
            } finally { isUpdating = false }
        }
    }

    SettingsScaffold(title = stringResource(R.string.nm_hands_title), onBack = onBack) {
        Text(stringResource(R.string.nm_screen_intro), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        error?.let { Column(Modifier.padding(horizontal = 16.dp)) { HandsProblemText(it) } }
        SettingsSection {
            SettingsSwitchRow(
                title = stringResource(R.string.nm_hands_switch),
                subtitle = stringResource(when {
                    enabled && readiness.ready -> R.string.nm_hands_status_ready
                    enabled -> R.string.nm_hands_status_missing
                    else -> R.string.nm_hands_status_off
                }),
                checked = enabled,
                onCheckedChange = { updatePreference { Hands.setEnabled(context, it) } },
                icon = Icons.Outlined.PhoneAndroid, enabled = !isUpdating, showDivider = false,
                iconColor = if (enabled) MuseTones.action else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HandsScreenControls()

        SettingsSection(header = stringResource(R.string.nm_hands_section_needs),
            footer = stringResource(R.string.nm_screen_android_detail)) {
            NeedRow(Icons.Outlined.Accessibility, stringResource(R.string.nm_hands_need_a11y), readiness.serviceOn,
                stringResource(R.string.nm_hands_need_on), stringResource(R.string.nm_hands_need_a11y_fix),
                onFix = { openAccessibilitySettings(context) })
            NeedRow(Icons.Outlined.Layers, stringResource(R.string.nm_hands_need_overlay), readiness.overlayOk,
                stringResource(R.string.nm_hands_need_granted), stringResource(R.string.nm_hands_need_overlay_fix),
                onFix = { openPreviewOverlaySettings(context) })
            NeedRow(Icons.Outlined.Layers, stringResource(R.string.nm_screen_shizuku), readiness.privilegedReady,
                stringResource(R.string.nm_hands_need_granted), stringResource(R.string.nm_screen_shizuku_setup),
                onFix = { scope.launch {
                    try { openShizukuSetup(context) }
                    catch (problem: Exception) {
                        if (problem is CancellationException) throw problem
                        error = problem.message ?: problem.javaClass.simpleName
                    }
                } })
            NeedRow(Icons.Outlined.Visibility, stringResource(R.string.nm_hands_need_model), readiness.model != null,
                readiness.model?.let { it.label + " · " + stringResource(whyText(it.why)) }.orEmpty(),
                stringResource(R.string.nm_hands_need_model_fix), onFix = onOpenProviders)
            SettingsRow(title = stringResource(R.string.nm_screen_android),
                subtitle = stringResource(if (readiness.androidOk) R.string.nm_hands_need_ok else R.string.nm_hands_status_missing),
                showDivider = false)
        }

        SettingsSection {
            SettingsSwitchRow(title = stringResource(R.string.nm_screen_disclosure),
                subtitle = stringResource(R.string.nm_screen_disclosure_detail), checked = disclosure,
                onCheckedChange = { updatePreference { ScreenPreferences.acceptDisclosure(context, it) } },
                enabled = !isUpdating, showDivider = false)
        }
        SettingsSection(header = stringResource(R.string.nm_screen_apps)) {
            SettingsRow(title = stringResource(R.string.nm_screen_apps_choose),
                subtitle = stringResource(R.string.nm_screen_apps_count, allowed.size),
                onClick = { isChoosingApps = true }, showDivider = false)
        }

        if (visionEntries.isNotEmpty()) {
            SettingsSection(header = stringResource(R.string.nm_hands_section_model), footer = stringResource(R.string.nm_hands_model_footer)) {
                SettingsRow(title = stringResource(R.string.nm_models_hands_title),
                    subtitle = readiness.model?.let { it.label + " · " + stringResource(whyText(it.why)) },
                    onClick = onOpenHandsModel, showDivider = false)
            }
        }
        SettingsSection(header = stringResource(R.string.nm_hands_section_rules)) {
            RuleRow(stringResource(R.string.nm_hands_rule_ladder))
            RuleRow(stringResource(R.string.nm_hands_rule_secrets))
            RuleRow(stringResource(R.string.nm_hands_rule_approvals))
            RuleRow(stringResource(R.string.nm_hands_rule_stop), last = true)
        }
        Spacer(Modifier.height(32.dp))
    }
    if (isChoosingApps) {
        HandsAuthorizedAppsDialog(allowed, isUpdating, onDismiss = { isChoosingApps = false }) { packageName, isAllowed ->
            updatePreference { ScreenPreferences.allowPackage(context, packageName, isAllowed) }
        }
    }
}

@Composable
private fun NeedRow(icon: ImageVector, title: String, ok: Boolean, okText: String, fixText: String,
    onFix: () -> Unit, showDivider: Boolean = true) {
    SettingsRow(title = title, subtitle = if (ok) okText else fixText, icon = icon,
        iconColor = if (ok) MuseTones.action else MaterialTheme.colorScheme.onSurfaceVariant,
        onClick = if (ok) null else onFix, showChevron = false, showDivider = showDivider, minHeight = 64.dp,
        trailing = { Text(stringResource(if (ok) R.string.nm_hands_need_ok else R.string.nm_hands_need_set_up),
            fontSize = 14.sp, fontWeight = FontWeight.Medium,
            color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MuseTones.action) })
}

@Composable
private fun RuleRow(text: String, last: Boolean = false) = SettingsRow(title = text, showDivider = !last, minHeight = 48.dp)

/** 系统权限入口只由真实用户点击，保持原手动导航能力。 */
private fun openAccessibilitySettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

/** 悬浮权限只在用户点击后申请，返回页面时由既有生命周期监听刷新状态。 */
private fun openPreviewOverlaySettings(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/** Binder权限请求放在后台，明确的用户点击才打开管理器。 */
private suspend fun openShizukuSetup(context: Context) {
    val requested = withContext(Dispatchers.IO) {
        ShizukuManager.refresh()
        ShizukuManager.snapshot.value.state == ShizukuManager.State.NEED_PERMISSION && ShizukuManager.requestPermission()
    }
    if (requested) return
    if (ShizukuManager.snapshot.value.state == ShizukuManager.State.NOT_INSTALLED) ShizukuManager.openInstallPage(context)
    else ShizukuManager.openShizukuApp(context)
}

/** 模型来源保持原页面的本地化说明。 */
private fun whyText(why: Hands.Why): Int = when (why) {
    Hands.Why.CHOSEN -> R.string.nm_hands_why_chosen
    Hands.Why.CHAT_PROVIDER -> R.string.nm_hands_why_chat_provider
    Hands.Why.DEFAULT -> R.string.nm_hands_why_default
    Hands.Why.CHAT -> R.string.nm_hands_why_chat
    Hands.Why.GROUP -> R.string.nm_hands_why_group
    Hands.Why.MENU -> R.string.nm_hands_why_menu
    Hands.Why.VISION_GROUP -> R.string.nm_hands_why_vision_group
    Hands.Why.ANY -> R.string.nm_hands_why_any
}
