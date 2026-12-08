package io.github.nanomuse.ui.focus.lock

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.openminis.app.R
import io.github.nanomuse.focus.lock.LockPermissions
import io.github.nanomuse.ui.focus.FocusUi
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * One row on the focus card: "Lock the phone", an info button and the switch. The allowed apps
 * and the permissions are in the info dialog and in the header's "…".
 * 从权限页返回时重新检查真实连接，未就绪的开关始终不可选。
 */
@Composable
fun LockManualControls(isSelected: Boolean, isFixedDuration: Boolean, onSelected: (Boolean) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var isReady by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                isReady = withContext(Dispatchers.IO) { LockPermissions.read(context).isReady }
                if (!isReady || !isFixedDuration) onSelected(false)
                delay(1500)
            }
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.nm_focus_lock_phone))
        IconButton(onClick = { info = true }) {
            Icon(Icons.Outlined.Info, stringResource(R.string.nm_focus_lock_info), tint = MuseTones.muted,
                modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.weight(1f))
        Switch(checked = isSelected && isFixedDuration, enabled = isReady && isFixedDuration,
            onCheckedChange = onSelected)
    }
    if (info) AlertDialog(
        onDismissRequest = { info = false },
        title = { Text(stringResource(R.string.nm_focus_lock_phone)) },
        text = { Text(stringResource(R.string.nm_lock_start_hint)) },
        confirmButton = { TextButton(onClick = { info = false }) { Text(stringResource(R.string.nm_focus_ok)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { info = false; FocusUi.view.value = "lock-whitelist" }) { Text(stringResource(R.string.nm_lock_whitelist)) }
                if (!isReady) TextButton(onClick = { info = false; FocusUi.view.value = "lock-permissions" }) { Text(stringResource(R.string.nm_lock_permissions)) }
            }
        },
    )
}
