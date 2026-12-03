package io.github.nanomuse.ui.focus

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import androidx.lifecycle.repeatOnLifecycle
import com.openminis.app.R
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.focus.*
import io.github.nanomuse.todo.*
import io.github.nanomuse.ui.home.MusePrimaryButton
import io.github.nanomuse.ui.home.MuseSecondaryButton
import io.github.nanomuse.ui.home.MuseTones
import io.github.nanomuse.ui.library.Segmented
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import java.time.*
import java.util.UUID

/** 计时显示局部刷新，完整历史用稳定ID惰性加载。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FocusTab(header:@Composable ()->Unit,bottomInset:Dp=0.dp) {
    val context=LocalContext.current
    val epoch by AccountData.epoch.collectAsState()
    key(epoch) {
        val stores=remember(epoch) { runCatching { FocusStore.get(context) to TodoStore.get(context) }.getOrNull() }
        if(stores==null) Column { header();Text(stringResource(R.string.nm_focus_error),Modifier.padding(24.dp)) }
        else FocusPage(stores.first,stores.second,header,bottomInset)
    }
}

/** 账号代次改变时重建页面草稿，不能把上一个账号输入带到新账号。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FocusPage(store:FocusStore,todo:TodoStore,header:@Composable ()->Unit,bottomInset:Dp) {
    val context=LocalContext.current
    var failed by remember(store) { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val rows by remember(store,reload) { store.observe().catch { if(it is CancellationException) throw it;failed=true } }.collectAsState(emptyList())
    val tasks by remember(todo,reload) { todo.observeTasks().catch { if(it is CancellationException) throw it;failed=true } }.collectAsState(emptyList())
    val locks=remember(store) { io.github.nanomuse.focus.lock.LockStore.get(context) }
    val lockRuns by remember(locks,reload) { locks.observeRuns().catch { if(it is CancellationException) throw it;failed=true } }.collectAsState(emptyList())
    val lockBySession=remember(lockRuns) { lockRuns.associateBy { it.sessionId } }
    val view by FocusUi.view.collectAsState()
    // 锁定设置是计时准备的一部分，进入子页时仍保留当前任务和计时配置。
    var chosenTask by rememberSaveable { mutableStateOf<String?>(null) }
    var mode by rememberSaveable { mutableStateOf("pomodoro") }
    var minutes by rememberSaveable { mutableStateOf("25") }
    var isForced by rememberSaveable { mutableStateOf(false) }
    if(view in setOf("lock-permissions","lock-whitelist","lock-settings","lock-plans")) {
        Column(Modifier.fillMaxSize().background(ChatColors.background)) {
            header()
            when(view) {
                "lock-plans" -> io.github.nanomuse.ui.focus.lock.LockPlanListScreen(locks,bottomInset)
                "lock-permissions" -> io.github.nanomuse.ui.focus.lock.LockPermissionsScreen(bottomInset)
                "lock-whitelist" -> io.github.nanomuse.ui.focus.lock.LockWhitelistScreen(locks,bottomInset)
                else -> io.github.nanomuse.ui.focus.lock.LockSettingsScreen(store,bottomInset)
            }
        }
        return
    }
    val pendingTask by FocusUi.taskId.collectAsState()
    val pendingReflection by io.github.nanomuse.ui.home.HomeBus.focusReflection.collectAsState()
    var picker by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<FocusSession?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var spans by remember(store) { mutableStateOf<List<FocusSpan>>(emptyList()) }
    val scope=rememberCoroutineScope()
    val backgrounds=remember(store) { FocusBackdropStore(context,store.ownerKey,store.ownerEpoch) }
    var showBackgrounds by remember { mutableStateOf(false) }
    var backgroundRevision by remember { mutableIntStateOf(0) }
    var selectedBackground by remember { mutableStateOf<java.io.File?>(null) }
    LaunchedEffect(backgroundRevision) {
        try { selectedBackground=backgrounds.file(backgrounds.selected()) }
        catch(cancelled:CancellationException) { throw cancelled }
        catch(_:Exception) { error=true }
    }
    var exportOwner by remember { mutableStateOf<Pair<String,Long>?>(null) }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri!=null && exportOwner==Pair(store.ownerKey,store.ownerEpoch)) scope.launch {
            try {
                val json=store.exportJson()
                withContext(Dispatchers.IO) { AccountData.withTodoOwnerMutation(store.ownerKey,store.ownerEpoch) {
                    checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(json) }
                } }
                android.widget.Toast.makeText(context,R.string.nm_focus_exported,android.widget.Toast.LENGTH_SHORT).show()
            } catch(cancelled:CancellationException) { throw cancelled } catch(_:Exception) { error=true }
        }
    }
    val exportRequested by FocusUi.exportRequested.collectAsState()
    LaunchedEffect(exportRequested) { if(exportRequested) {
        FocusUi.exportRequested.value=false;exportOwner=Pair(store.ownerKey,store.ownerEpoch)
        exporter.launch("nanomuse-focus-${LocalDate.now()}.json")
    } }
    // 首次开始先问通知权限，回答之后再开表；否则全屏计时会盖住系统授权框。
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    var startAfterPermission by remember { mutableStateOf(false) }
    var permissionAnswers by remember { mutableIntStateOf(0) }
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionAnswers++ }
    val active=rows.firstOrNull { it.status in setOf("running","paused") }
    val task=tasks.firstOrNull { it.id==chosenTask }
    // 账号切换由外层key(epoch)重建草稿；这里不再清空，否则每次切回本页都会丢掉已输入的标题和已选任务。
    LaunchedEffect(pendingTask) { pendingTask?.let { chosenTask=it;FocusUi.taskId.value=null } }
    LaunchedEffect(store,reload,rows) {
        try { store.refresh();spans=store.spans() }
        catch(cancelled:CancellationException) { throw cancelled }
        catch(_:Exception) { failed=true }
    }
    fun perform(action:String,row:FocusSession?=active) {
        if(busy) return
        // 直接读取请求状态，覆盖Compose尚未重组时再次点击删除的窗口。
        if(action=="delete" && io.github.nanomuse.ui.home.HomeBus.focusReflection.value!=null) return
        val duration=minutes.toIntOrNull()
        if(action=="start" && (duration==null || duration !in 1..180 || (task==null && mode!="break"))) { error=true;return }
        if(action=="start" && !askedNotifications && android.os.Build.VERSION.SDK_INT>=33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            askedNotifications=true;startAfterPermission=true
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        busy=true;error=false
        // 专注都挂在待办上；只有休息不需要任务，标题用模式名。
        val startTitle=task?.title ?: context.getString(modeLabel(mode))
        scope.launch {
            try {
                if(action=="start" && isForced) {
                    // 强制正计时以正计时上限为截止，用户在锁页主动结束。
                    val lockMs=if(mode=="stopwatch") FocusStore.MAX_SESSION_MS else (duration ?: 25)*60_000L
                    io.github.nanomuse.focus.lock.LockController.startManual(context,
                        startTitle,task?.id,lockMs,mode) { sessionId ->
                        backgrounds.bind(sessionId)
                    }
                    return@launch
                }
                val saved=store.command(action,UUID.randomUUID().toString(),row?.id,row?.revision,startTitle,task?.id,mode,duration ?: 25)
                deleting=null
                if(action=="start") {
                    backgrounds.bind(saved.id)
                    FocusImmersiveActivity.open(context,store.ownerKey,saved.id)
                }
            }
            catch(cancelled:CancellationException) { throw cancelled }
            catch(_:Exception) { error=true }
            finally { busy=false }
        }
    }
    LaunchedEffect(permissionAnswers) { if(permissionAnswers>0 && startAfterPermission) { startAfterPermission=false;perform("start",null) } }
    // 进入页面时预选一件任务（最近专注过的未完成任务，其次今天的第一件）；用户选过的不替换，已完成的才换。
    LaunchedEffect(tasks,rows) {
        val chosen=tasks.firstOrNull { it.id==chosenTask }
        if(chosenTask==null || chosen?.status=="done") defaultFocusTask(tasks,rows)?.let { chosenTask=it }
    }
    val recordsSegment by FocusUi.recordsSegment.collectAsState()
    val helpOpen by FocusUi.helpOpen.collectAsState()
    var customOpen by remember { mutableStateOf(false) }
    val modes=listOf("pomodoro","stopwatch","break")
    Column(Modifier.fillMaxSize().background(ChatColors.background).imePadding()) {
        header()
        val listState=androidx.compose.foundation.lazy.rememberLazyListState()
        io.github.nanomuse.ui.home.ScrollToTopOnReselect(listState)
        LazyColumn(Modifier.weight(1f),state=listState,contentPadding=PaddingValues(start=20.dp,end=20.dp,top=8.dp,bottom=bottomInset+24.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            if(failed || error) item(key="error") {
                io.github.nanomuse.ui.home.MuseErrorState(stringResource(R.string.nm_focus_error)) { failed=false;error=false;reload++ }
            }
            if(view=="timer") {
                // 准备和进行中是同一张卡：进行中数字走动，按钮换成全屏、暂停和结束。
                item(key="card") {
                    FocusCard(active,store,selectedBackground,
                        idleMs=if(mode=="stopwatch") 0L else (minutes.toLongOrNull() ?: 0L)*60_000L,
                        title=active?.title ?: task?.title ?: if(mode=="break") stringResource(modeLabel("break")) else null,
                        onPickTask=if(active==null && mode!="break") ({ picker=true }) else null,
                        onChangeBackground={ showBackgrounds=true })
                }
                if(active!=null) {
                    item(key="fullscreen") {
                        MusePrimaryButton(stringResource(R.string.nm_focus_enter_fullscreen),{ FocusImmersiveActivity.open(context,store.ownerKey,active.id) },
                            Modifier.fillMaxWidth(),icon=Icons.Outlined.Fullscreen)
                    }
                    item(key="controls") { Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        MuseSecondaryButton(stringResource(if(active.status=="paused") R.string.nm_focus_resume else R.string.nm_focus_pause),
                            { perform(if(active.status=="paused") "resume" else "pause") },Modifier.weight(1f),enabled=!busy)
                        MuseSecondaryButton(stringResource(R.string.nm_focus_finish),{ perform("finish") },Modifier.weight(1f),enabled=!busy)
                    } }
                } else {
                    item(key="mode") {
                        Segmented(labels=modes.map { stringResource(modeLabel(it)) },selected=modes.indexOf(mode).coerceAtLeast(0),
                            onSelect={ val choice=modes[it];mode=choice;minutes=if(choice=="break") "5" else "25" })
                    }
                    if(mode!="stopwatch") item(key="minutes") {
                        val presets=if(mode=="break") listOf(5,10,15,20) else listOf(5,25,45,60)
                        val custom=minutes.toIntOrNull()?.takeIf { it !in presets }
                        // The same choice style as the Tasks filters next door: grey when off, ink when on.
                        val chipColors=FilterChipDefaults.filterChipColors(containerColor=MuseTones.surface2,
                            selectedContainerColor=MuseTones.ink,selectedLabelColor=MuseTones.onInk)
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            presets.forEach { value -> FilterChip(selected=minutes==value.toString(),onClick={ minutes=value.toString() },
                                label={ Text(stringResource(R.string.nm_focus_minutes,value)) },colors=chipColors,border=null) }
                            FilterChip(selected=custom!=null,onClick={ customOpen=true },
                                label={ Text(if(custom!=null) stringResource(R.string.nm_focus_minutes,custom) else stringResource(R.string.nm_focus_custom)) },
                                colors=chipColors,border=null)
                        }
                    }
                    item(key="lock") { io.github.nanomuse.ui.focus.lock.LockManualControls(isForced,true,{ isForced=it }) }
                    item(key="start") {
                        MusePrimaryButton(stringResource(R.string.nm_focus_start),{ perform("start",null) },Modifier.fillMaxWidth(),
                            enabled=!busy && !failed && (task!=null || mode=="break"),icon=Icons.Outlined.PlayArrow)
                    }
                }
                if(busy) item(key="busy") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                item(key="today") { Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(stringResource(R.string.nm_focus_today_line,formatFocusSpoken(FocusStatistics.duration(spans,LocalDate.now(),LocalDate.now().plusDays(1)))),
                        Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,color=MuseTones.muted)
                    TextButton(onClick={ FocusUi.recordsSegment.value=0;FocusUi.view.value="records" }) { Text(stringResource(R.string.nm_focus_all_records)+" \u203A") }
                } }
                items(rows.filter { it.status=="finished" }.take(3),key={it.id}) { row ->
                    FocusRecord(row,lockBySession[row.id],isOpening=pendingReflection?.sessionId==row.id,
                        canOpen=!busy && pendingReflection==null,onDelete={
                        if(!busy && io.github.nanomuse.ui.home.HomeBus.focusReflection.value==null) deleting=row
                    },onReflect={
                        if(!busy) io.github.nanomuse.ui.home.HomeBus.showFocusReflection(FocusReflectionRequest(store.ownerKey,store.ownerEpoch,row.id))
                    })
                }
            } else {
                // 记录页：历史和统计合并，用分段控件切换。
                item(key="segments") {
                    Segmented(labels=listOf(stringResource(R.string.nm_focus_seg_history),stringResource(R.string.nm_focus_seg_stats)),
                        selected=recordsSegment,onSelect={ FocusUi.recordsSegment.value=it })
                }
                if(recordsSegment==0) {
                    item(key="hint") { Text(stringResource(R.string.nm_focus_history_hint),style=MaterialTheme.typography.bodySmall,color=MuseTones.muted) }
                    if(rows.none { it.status=="finished" }) item(key="empty") { Text(stringResource(R.string.nm_focus_empty),color=MuseTones.muted) }
                    items(rows.filter { it.status=="finished" },key={it.id}) { row ->
                        FocusRecord(row,lockBySession[row.id],isOpening=pendingReflection?.sessionId==row.id,
                            canOpen=!busy && pendingReflection==null,onDelete={
                            if(!busy && io.github.nanomuse.ui.home.HomeBus.focusReflection.value==null) deleting=row
                        },onReflect={
                            if(!busy) io.github.nanomuse.ui.home.HomeBus.showFocusReflection(FocusReflectionRequest(store.ownerKey,store.ownerEpoch,row.id))
                        })
                    }
                } else {
                    item(key="stats") { FocusStats(rows,spans,lockRuns,tasks) }
                }
            }
        }
    }
    if(customOpen) {
        var draft by remember { mutableStateOf(minutes) }
        val valid=draft.toIntOrNull()?.let { it in 1..180 } == true
        AlertDialog(onDismissRequest={ customOpen=false },title={ Text(stringResource(R.string.nm_focus_custom_title)) },
            text={ OutlinedTextField(draft,{ draft=it.filter(Char::isDigit).take(3) },label={ Text(stringResource(R.string.nm_focus_custom_minutes)) },
                singleLine=true,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number)) },
            confirmButton={ TextButton(enabled=valid,onClick={ minutes=draft;customOpen=false }) { Text(stringResource(R.string.nm_focus_ok)) } },
            dismissButton={ TextButton(onClick={ customOpen=false }) { Text(stringResource(R.string.nm_todo_close)) } })
    }
    if(helpOpen) AlertDialog(onDismissRequest={ FocusUi.helpOpen.value=false },title={ Text(stringResource(R.string.nm_focus_how_it_works)) },
        text={ Text(stringResource(R.string.nm_focus_timer_hint)) },
        confirmButton={ TextButton(onClick={ FocusUi.helpOpen.value=false }) { Text(stringResource(R.string.nm_focus_ok)) } })
    if(showBackgrounds) FocusBackdropPicker(backgrounds,{showBackgrounds=false},{backgroundRevision++})
    // 选择器里可以就地新建待办，新建的待办直接选中，并出现在待办列表里。
    if(picker) FocusTaskPicker(tasks,todo,onPick={chosenTask=it;picker=false},onDismiss={picker=false})
    deleting?.let { row -> AlertDialog(onDismissRequest={if(!busy) deleting=null},title={Text(stringResource(R.string.nm_focus_delete))},
        text={Text(stringResource(R.string.nm_focus_delete_hint))},confirmButton={TextButton(enabled=!busy && pendingReflection==null,onClick={perform("delete",row)}){Text(stringResource(R.string.nm_focus_delete))}},
        dismissButton={TextButton(enabled=!busy,onClick={deleting=null}){Text(stringResource(R.string.nm_todo_close))}}) }
}

/** Most recently focused open task, else the first open task planned or due today. */
private fun defaultFocusTask(tasks:List<TodoTask>,rows:List<FocusSession>):String? {
    val open=tasks.filter { it.status!="done" }.associateBy { it.id }
    if(open.isEmpty()) return null
    rows.firstNotNullOfOrNull { row -> row.taskId?.let(open::get) }?.let { return it.id }
    val today=LocalDate.now().toEpochDay()
    return open.values.firstOrNull { it.scheduledDay==today || it.dueDay==today }?.id
}

/**
 * The focus card (docs/design.md): the chosen landscape or picture, the time in large tabular
 * figures and the task. Ready and running are the same card; only the figures start to move.
 * The small button in the corner is the only way to change the background.
 */
@Composable
private fun FocusCard(active:FocusSession?,store:FocusStore,background:java.io.File?,idleMs:Long,title:String?,
    onPickTask:(()->Unit)?,onChangeBackground:()->Unit) {
    val white=androidx.compose.ui.graphics.Color.White
    val shade=androidx.compose.ui.graphics.Color.Black
    Surface(shape=RoundedCornerShape(26.dp)) {
        Box(Modifier.fillMaxWidth().height(220.dp)) {
            FocusLandscape(Modifier.fillMaxSize())
            background?.let { coil.compose.AsyncImage(it,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(
                androidx.compose.ui.graphics.Color.Transparent,shade.copy(alpha=.6f)))))
            IconButton(onClick=onChangeBackground,modifier=Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                Icon(Icons.Outlined.Wallpaper,stringResource(R.string.nm_focus_change_background),tint=white,
                    modifier=Modifier.background(shade.copy(alpha=.3f),androidx.compose.foundation.shape.CircleShape).padding(7.dp).size(20.dp))
            }
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                if(active!=null) FocusCardClock(active,store)
                else Text(formatFocusDuration(idleMs),style=focusFigures(),color=white)
                val label=title ?: stringResource(R.string.nm_focus_choose_task)
                if(onPickTask!=null) Row(Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel=stringResource(R.string.nm_focus_choose_task),onClick=onPickTask)
                    .heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(label,Modifier.weight(1f,fill=false),color=white,style=MaterialTheme.typography.titleMedium,
                        fontWeight=FontWeight.SemiBold,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Icon(Icons.Outlined.ExpandMore,null,Modifier.size(20.dp),tint=white)
                } else Text(label,color=white,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold,
                    maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun focusFigures()=MaterialTheme.typography.displayMedium.copy(fontWeight=FontWeight.Medium,fontFeatureSettings="tnum")

/** 秒表只重组自己的区域，到达目标才请求持久结算。 */
@Composable
private fun FocusCardClock(row:FocusSession,store:FocusStore) {
    val context=LocalContext.current
    var elapsed by remember(row) { mutableLongStateOf(FocusStore.elapsed(row,context)) }
    val lifecycleOwner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(row.id,row.revision) {
        // 只在页面可见时走表。应用在后台时由闹钟结算并发“已结束”通知；
        // 若这里在后台先结算，会把还没送达的闹钟取消，计时就无声结束。
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while(row.status=="running") {
                elapsed=FocusStore.elapsed(row,context)
                if(elapsed>=row.targetMs) {
                    try { store.refresh() } catch(cancelled:CancellationException) { throw cancelled }
                    catch(_:Exception) { delay(2000);continue }
                    break
                }
                // 对齐到下一个整秒再刷新：固定等1000毫秒会随处理耗时逐渐漂移，显示上偶尔跳过一秒。
                delay(1000-elapsed%1000+10)
            }
        }
    }
    val white=androidx.compose.ui.graphics.Color.White
    val shown=if(row.mode=="stopwatch") elapsed else (row.targetMs-elapsed).coerceAtLeast(0)
    Text(formatFocusDuration(shown),style=focusFigures(),color=white)
    // 正计时没有目标时长，进度条没有意义；改为显示开始时刻。
    Text(listOfNotNull(stringResource(modeLabel(row.mode)),
        if(row.status=="paused") stringResource(R.string.nm_focus_paused) else null,
        // the phone's own 12- or 24-hour clock, like every other time in the app
        if(row.mode=="stopwatch") stringResource(R.string.nm_focus_started_at,
            android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(row.startedAt))) else null,
    ).joinToString(" \u00B7 "),style=MaterialTheme.typography.labelLarge,color=white.copy(alpha=.85f))
    if(row.mode!="stopwatch") LinearProgressIndicator(progress={ (elapsed.toFloat()/row.targetMs).coerceIn(0f,1f) },
        modifier=Modifier.fillMaxWidth(),color=white,trackColor=white.copy(alpha=.3f),
        drawStopIndicator={}) // no end dot: at 0 it reads as a stray point
}

/** "8 min", "1 h 5 min": the day's total in words, not a clock reading. */
@Composable
private fun formatFocusSpoken(ms:Long):String {
    val minutes=(ms.coerceAtLeast(0)/60_000).toInt()
    return if(minutes>=60) stringResource(R.string.nm_focus_hours_minutes,minutes/60,minutes%60)
    else stringResource(R.string.nm_focus_minutes,minutes)
}

/** 卡片采用App相同圆角与留白。 */
@Composable
internal fun FocusPanel(content:@Composable ColumnScope.()->Unit) {
    Surface(shape=RoundedCornerShape(22.dp),color=MuseTones.surface,border=androidx.compose.foundation.BorderStroke(1.dp,MuseTones.hairline)) {
        Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
    }
}

@Composable
private fun FocusRecord(row:FocusSession,lock:io.github.nanomuse.focus.lock.LockRun?,isOpening:Boolean,canOpen:Boolean,onDelete:()->Unit,onReflect:()->Unit) { FocusPanel {
    Row(verticalAlignment=Alignment.CenterVertically) { Text(row.title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        IconButton(onClick=onDelete,enabled=canOpen) { Icon(Icons.Outlined.DeleteOutline,stringResource(R.string.nm_focus_delete)) } }
    Text(formatFocusRange(row.startedAt,row.endedAt ?: row.startedAt),style=MaterialTheme.typography.bodySmall)
    Text(formatFocusDuration(row.elapsedMs)+" · "+stringResource(modeLabel(row.mode)),fontWeight=FontWeight.SemiBold)
    if(row.groupName.isNotBlank()) Text(row.groupName,style=MaterialTheme.typography.labelMedium)
    io.github.nanomuse.ui.focus.lock.LockRecordBadge(lock)
    if(row.mode!="break") TextButton(onClick=onReflect,enabled=canOpen) {
        if(isOpening) CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
        else Icon(Icons.Outlined.EditNote,null,Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.nm_focus_reflection))
    }
} }

internal fun modeLabel(mode:String):Int=when(mode){"stopwatch"->R.string.nm_focus_stopwatch;"break"->R.string.nm_focus_break;else->R.string.nm_focus_pomodoro}
internal fun formatFocusDuration(ms:Long):String { val seconds=ms.coerceAtLeast(0)/1000;return if(seconds>=3600) "%d:%02d:%02d".format(seconds/3600,seconds/60%60,seconds%60) else "%02d:%02d".format(seconds/60,seconds%60) }
/** A record's span in the phone's own date order and 12- or 24-hour clock ("Nov 18, 12:46 – 1:12 AM"). */
@Composable
internal fun formatFocusRange(start:Long,end:Long):String =
    android.text.format.DateUtils.formatDateRange(LocalContext.current, start, end,
        android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)
