package io.github.nanomuse.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.openminis.app.R
import com.openminis.app.i18n.LocaleWrap
import com.openminis.app.ui.theme.MinisTheme
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.coach.CoachDay
import io.github.nanomuse.coach.CoachRuntime
import io.github.nanomuse.todo.widget.TodoWidgetActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

/** 从训练卡片打开选择器，关闭后保留原来的聊天与导航栈。 */
class CoachPickerActivity : ComponentActivity() {
    /** 跟随应用的语言设置。 */
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(LocaleWrap.wrap(newBase))

    /** 后台读取课程，账号切换时及时关闭旧列表。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
        val owner = intent.data?.lastPathSegment.orEmpty()
        val epoch = AccountData.epoch.value
        lifecycleScope.launch {
            val lessons = loadChoices(widgetId, owner)
            if (lessons.isEmpty() || epoch != AccountData.epoch.value) {
                QuickWidgets.request(applicationContext, WidgetTarget.COACH)
                finish()
                return@launch
            }
            setContent {
                val currentEpoch by AccountData.epoch.collectAsState()
                if (epoch != currentEpoch) LaunchedEffect(currentEpoch) { finish() }
                else MinisTheme {
                    CoachPicker(lessons, intent.getStringExtra(CURRENT), { finish() }) { course ->
                        if (!isFinishing && epoch == AccountData.epoch.value) {
                            // 交回组件的串行通道，重新核对组件、账号和课程是否仍有效。
                            WidgetLinks.command(applicationContext, widgetId, "coach.pick", owner, course).send()
                        }
                        finish()
                    }
                }
            }
        }
    }

    private suspend fun loadChoices(id: Int, owner: String): List<WidgetLesson> = withContext(Dispatchers.IO) {
        try {
            AccountData.requireAvailable()
            val manager = AppWidgetManager.getInstance(applicationContext)
            check(id in manager.getAppWidgetIds(ComponentName(applicationContext, CoachWidgetProvider::class.java)))
            check(owner == TodoWidgetActions.ownerToken(AccountData.key(applicationContext)))
            val zone = ZoneId.systemDefault()
            CoachWidget.choices(CoachRuntime.service(applicationContext).state.value,
                CoachDay.key(System.currentTimeMillis(), zone), zone)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val CURRENT = "current_course"

        /** 每个组件和账号独立持有入口，当前选项随着卡片刷新。 */
        internal fun open(context: Context, id: Int, owner: String, current: String): PendingIntent {
            val intent = Intent(context, CoachPickerActivity::class.java)
                .setData(Uri.Builder().scheme("nivo-widget").authority("coach-picker").appendPath(owner).build())
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(CURRENT, current)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            return PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}

/** 整行可以选择，课程较多时仅列表滚动，取消入口始终可见。 */
@Composable
internal fun CoachPicker(lessons: List<WidgetLesson>, current: String?, dismiss: () -> Unit, pick: (String) -> Unit) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.nm_widget_switch_course)) },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.nm_cancel)) } },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                items(lessons, key = { it.track.course.id }) { lesson ->
                    val course = lesson.track.course
                    val selected = course.id == current
                    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
                        .selectable(selected, role = Role.RadioButton) { pick(course.id) }
                        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(course.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            Text(CoachWidget.unitLabel(context, lesson), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        RadioButton(selected, onClick = null)
                    }
                }
            }
        })
}
