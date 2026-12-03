package com.openminis.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudQueue // nanoMuse: nanoMuse Cloud row
import androidx.compose.material.icons.outlined.Computer // nanoMuse: Computers row
import androidx.compose.material.icons.outlined.TouchApp // nanoMuse: Hands row
import androidx.compose.material.icons.outlined.Storage // nanoMuse: Data controls row
import androidx.compose.material.icons.outlined.Language // nanoMuse: Network row
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Link // nanoMuse: the Connectors row
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.FrontHand
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState // nanoMuse
import androidx.compose.runtime.collectAsState // nanoMuse: the hub's device list for the Coding row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.openminis.app.BuildConfig
import com.openminis.app.R
import com.openminis.app.ui.components.openExternalUrl
import com.openminis.app.i18n.uppercaseForDisplay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onProvidersClick: () -> Unit,
    onModelGroupsClick: () -> Unit,
    onRootfsClick: () -> Unit = {},
    onBackupClick: () -> Unit = {},
    onEnvVarsClick: () -> Unit = {},
    onSkillsClick: () -> Unit = {},
    onTerminalClick: () -> Unit = {},
    onMemoryClick: () -> Unit = {},
    // [T-mcp-integration-android] MCP Integrations page, listed directly below
    // Memory. Default no-op for callers that haven't wired the route yet.
    onMcpClick: () -> Unit = {},
    // [T-soul-md] Soul settings page lives between Skills and Memory in the
    // Agent Runtime section; default no-op for callers that haven't wired
    // the route yet.
    onSoulClick: () -> Unit = {},
    onSystemFilesClick: () -> Unit = {}, // nanoMuse
    onAvatarClick: () -> Unit = {}, // nanoMuse
    onModelsClick: () -> Unit = {}, // nanoMuse: Settings → Models (the four slots: chat, the screen, pictures, clips)
    onCloudClick: () -> Unit = {}, // nanoMuse: Settings → nanoMuse Cloud (the starter allowance)
    onHandsClick: () -> Unit = {}, // nanoMuse: Settings → Hands (the screen as a hand)
    onDataControlsClick: () -> Unit = {}, // nanoMuse: Settings → Data controls (what nanoMuse Cloud keeps)
    onNetworkClick: () -> Unit = {}, // nanoMuse: Settings → Network (the proxy for own providers)
    onComputersClick: () -> Unit = {}, // nanoMuse: Settings → Computers (the phone drives a PC)
    onCodingClick: () -> Unit = {}, // nanoMuse: Settings → Coding agents (Cursor/Codex/Claude Code on the account's computers)
    onConnectorsClick: () -> Unit = {}, // nanoMuse: Settings → Connectors (the services the agent can be let into)
    onPermissionsClick: () -> Unit = {},
    onUsageClick: () -> Unit = {},
    onAppearanceClick: () -> Unit = {},
    onLogsClick: () -> Unit = {},
    // T219-2: Mount External Folders entry. Default no-op for any caller
    // that hasn't wired the route yet.
    onMountedFoldersClick: () -> Unit = {},
    // T235: Shared Folders entry (Shared / Skills / Memory). Default no-op
    // for back-compat with callers wired before T235.
    onSharedFoldersClick: () -> Unit = {},
    // T50: Background & Notifications screen (battery optimisation +
    // OEM autostart guidance). Default no-op so older callers/tests
    // don't need to be retrofitted.
    onBackgroundClick: () -> Unit = {},
    // Hook accepted for forward-compat with AppNavigation's About route. The
    // About row below still has a TODO onClick in HEAD; future settings-bucket
    // work will wire this through.
    onAboutClick: () -> Unit = {},
) {
    val context = LocalContext.current
    // nanoMuse: Muse's settings page — the round back glyph, the title centred,
    // white cards of outlined-glyph rows on the grey canvas, no section headers
    // or subtitles. Every OpenMinis entry is kept; they are regrouped the way
    // Muse groups its own (the agent, the data on the phone, the app, about).
    // The card at the top stands where Muse's plan card stands and shows the
    // model the agent talks to, now that the home header no longer does; it
    // opens Settings → Models (0.1.41), the page of the four slots.
    val providerRepo = (context.applicationContext as? com.openminis.app.MinisApp)?.providerRepositoryOrNull
    val providerConfig = providerRepo?.config?.collectAsState()?.value
    val defaultGroup = providerConfig?.let { cfg -> cfg.modelGroups.firstOrNull { it.id == cfg.defaultPrimaryGroupId } ?: cfg.modelGroups.firstOrNull() }
    val firstEntry = providerConfig?.let { cfg -> defaultGroup?.memberEntryIds?.firstNotNullOfOrNull { id -> cfg.modelEntries.firstOrNull { it.id == id } } }
    val firstInstance = providerConfig?.instances?.firstOrNull { it.id == firstEntry?.providerInstanceId }
    val modelLine = listOfNotNull(firstInstance?.let { io.github.nanomuse.models.ModelSlots.providerLabel(context, it) }, firstEntry?.model?.id).joinToString(" · ")
    // nanoMuse: 首页复用所有设置子页的容器、安全区和滚动处理。
    SettingsScaffold(title = stringResource(R.string.settings_title), onBack = onBack) {
            // -- The model (Muse: the plan card) --
            io.github.nanomuse.ui.muse.MuseCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onModelsClick) // nanoMuse: the Models page, not the model groups
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.nm_models_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (defaultGroup == null) stringResource(R.string.nm_settings_no_model_sub)
                                else modelLine.ifEmpty { stringResource(R.string.nm_settings_no_model) },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.nm_settings_change_model),
                        style = MaterialTheme.typography.labelLarge,
                        color = io.github.nanomuse.ui.home.MuseTones.action,
                    )
                }
                io.github.nanomuse.ui.muse.MuseRowDivider(inset = 16.dp)
                // Mosaic: no relay account row; the personal build talks to the owner's providers only.
                io.github.nanomuse.ui.muse.MuseRow(
                    title = stringResource(R.string.settings_manage_providers),
                    icon = Icons.Outlined.Lock,
                    onClick = onProvidersClick,
                )
                io.github.nanomuse.ui.muse.MuseRowDivider()
                // nanoMuse: the image and video models moved into the Models card above (0.1.41).
                io.github.nanomuse.ui.muse.MuseRow(
                    title = stringResource(R.string.settings_token_usage),
                    icon = Icons.Outlined.BarChart,
                    onClick = onUsageClick,
                )
            }
            // nanoMuse: no extra gap here; each section below brings its own 24dp, so every card is spaced alike.

            // -- The agent --
            SettingsSection { // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_soul), icon = Icons.Outlined.AutoAwesome, onClick = onSoulClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.nm_avatar_title), icon = Icons.Outlined.Face, onClick = onAvatarClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_memory), icon = Icons.Outlined.Psychology, onClick = onMemoryClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.nm_sysfiles_title), icon = Icons.Outlined.Description, onClick = onSystemFilesClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_skills), icon = Icons.Outlined.Extension, onClick = onSkillsClick) // nanoMuse:
                // nanoMuse: one entry for every service the agent can be let into — the connectors
                // catalogue, with the person's own MCP servers behind it (the MCP page is reached from there).
                SettingsRow(title = stringResource(R.string.nm_connectors_title), icon = Icons.Outlined.Link, onClick = onConnectorsClick) // nanoMuse:
                // nanoMuse: the phone's screen as a hand — off by default.
                SettingsRow( // nanoMuse:
                    title = stringResource(R.string.nm_hands_title),
                    icon = Icons.Outlined.TouchApp,
                    // nanoMuse: On or Off at the row's end, as before, so the row keeps its neighbours' height.
                    trailing = {
                        Text(
                            stringResource(if (io.github.nanomuse.hands.Hands.enabled(context)) R.string.nm_hands_on else R.string.nm_hands_off),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = onHandsClick,
                )
                // Mosaic: no Computers or Coding agents rows; both need the relay's hub.
                SettingsRow(title = stringResource(R.string.settings_env_vars), icon = Icons.Outlined.Terminal, onClick = onEnvVarsClick, showDivider = false) // nanoMuse: last row, no line on the card's edge
            }

            // -- The phone: what the agent may touch, where its files live --
            SettingsSection { // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_section_permissions), icon = Icons.Outlined.Shield, onClick = onPermissionsClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.bg_section_header), icon = Icons.Outlined.BatteryFull, onClick = onBackgroundClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_section_storage), icon = Icons.Outlined.Inventory2, onClick = onRootfsClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_shared_folders), icon = Icons.Outlined.Folder, onClick = onSharedFoldersClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_mount_external_folders), icon = Icons.Outlined.FolderShared, onClick = onMountedFoldersClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_backup_restore), icon = Icons.Outlined.Backup, onClick = onBackupClick, showDivider = false) // nanoMuse: last row
            }

            // -- The app --
            SettingsSection { // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_section_appearance), icon = Icons.Outlined.Palette, onClick = onAppearanceClick) // nanoMuse:
                // Mosaic: no data controls row; it governed what the relay kept of the chats.
                // nanoMuse: network — the HTTP proxy for own providers and the ChatGPT plan.
                SettingsRow(title = stringResource(R.string.nm_network_title), icon = Icons.Outlined.Language, onClick = onNetworkClick) // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_section_logs), icon = Icons.Outlined.Description, onClick = onLogsClick, showDivider = false) // nanoMuse: last row
            }

            // -- About --
            SettingsSection { // nanoMuse:
                SettingsRow(title = stringResource(R.string.settings_about_minis), icon = Icons.Outlined.Info, onClick = onAboutClick, showDivider = false) // nanoMuse: only row
                // Mosaic: no privacy-policy, feedback or version rows: they open the nanoMuse site and
                // GitHub, and the version row checks for releases over the network.
            }

        Spacer(Modifier.height(24.dp)) // nanoMuse:
    }

    // nanoMuse: 首页改用 SettingsComponents.kt 的 SettingsSection 和 SettingsRow，原来的私有分组辅助函数已移除。
    // nanoMuse: 本地版移除项目反馈链接及其旧弹层。
}

