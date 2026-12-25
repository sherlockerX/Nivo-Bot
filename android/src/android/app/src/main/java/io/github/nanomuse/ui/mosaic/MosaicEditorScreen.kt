package io.github.nanomuse.ui.mosaic

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withStarted
import com.openminis.app.R
import com.openminis.app.service.SessionActivityTracker
import com.openminis.app.ui.chat.createCameraOutputUri
import com.openminis.app.ui.components.FullscreenImageViewer
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.mosaic.MosaicCrop
import io.github.nanomuse.mosaic.MosaicDraft
import io.github.nanomuse.mosaic.MosaicEditPhoto
import io.github.nanomuse.mosaic.MosaicPhotoImport
import io.github.nanomuse.mosaic.MosaicSaveException
import io.github.nanomuse.mosaic.MosaicShape
import io.github.nanomuse.mosaic.MosaicStore
import io.github.nanomuse.ui.home.MuseTones
import io.github.nanomuse.ui.muse.MuseRow
import io.github.nanomuse.ui.muse.MuseTopAppBar
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate
import java.util.UUID
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.todo.TodoSelection
import io.github.nanomuse.todo.TodoStore
import kotlinx.coroutines.flow.emptyFlow

/** 图库按归档标识定位照片，不依赖照片在草稿中的位置。 */
const val ROUTE_MOSAIC_EDIT = "nanomuse/mosaic/edit?day={day}&habit={habit}&entry={entry}&source={source}&draft={draft}&photo={photo}&gallery={gallery}"

private data class PhotoImport(val uris: List<Uri>, val replace: Boolean = false, val cleanup: File? = null)

/** Where the editor starts: straight in the camera or the picker, in the text field, or nowhere in particular. */
enum class MosaicEditSource { NONE, CAMERA, ALBUM, TEXT }

fun mosaicEditRoute(
    day: Long,
    habitId: String? = null,
    entryId: String? = null,
    source: MosaicEditSource = MosaicEditSource.NONE,
    draftId: String? = null,
    photoId: String? = null,
    fromGallery: Boolean = false,
): String = buildString {
    append("nanomuse/mosaic/edit?day=").append(day)
    if (habitId != null) append("&habit=").append(Uri.encode(habitId))
    if (entryId != null) append("&entry=").append(Uri.encode(entryId))
    append("&source=").append(source.name)
    if (draftId != null) append("&draft=").append(Uri.encode(draftId))
    if (photoId != null) append("&photo=").append(Uri.encode(photoId))
    append("&gallery=").append(fromGallery)
}

/** 照片顺序和逐图标签随草稿保留，只有首图使用记录的裁切参数。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MosaicEditorScreen(
    day: Long,
    habitId: String?,
    entryId: String?,
    source: MosaicEditSource,
    onClose: () -> Unit,
    onGalleryDeleted: (String) -> Unit,
    /** A kept draft opened from the day page's "Continue": its own id, which may differ from the target's after a date change. */
    draftKey: String? = null,
    initialPhotoId: String? = null,
    fromGallery: Boolean = false,
) {
    val context = LocalContext.current
    val store = remember { MosaicStore.get(context) }
    // 编辑器固定发起时的账号，切换后保留文字并禁止把旧选择写到新账号。
    val todoStore = remember { runCatching { TodoStore.get(context) }.getOrNull() }
    val accountEpoch by AccountData.epoch.collectAsState()
    val taskFlow = remember(todoStore) { todoStore?.observeTasks() ?: emptyFlow() }
    val availableTasks by taskFlow.collectAsState(initial = emptyList())
    val editorOperation = remember { AccountData.captureOperation() }
    val isTaskOwnerCurrent = todoStore != null && accountEpoch == todoStore.ownerEpoch && editorOperation.isCurrent()
    var taskSelections by remember { mutableStateOf<List<TodoSelection>>(emptyList()) }
    val focusStore = remember { runCatching { io.github.nanomuse.focus.FocusStore.get(context) }.getOrNull() }
    var focusSelections by remember { mutableStateOf<List<String>>(emptyList()) }
    var savedFocusLinks by remember { mutableStateOf<List<io.github.nanomuse.focus.FocusEntryLink>>(emptyList()) }
    var focusRecords by remember { mutableStateOf<List<io.github.nanomuse.focus.FocusSession>>(emptyList()) }
    var savedTaskTitles by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var taskLoadFailed by remember { mutableStateOf(false) }
    val formats = rememberMosaicFormats()
    val coroutines = rememberCoroutineScope()
    val today = rememberToday()
    val lifecycleOwner = LocalLifecycleOwner.current

    var draft by remember { mutableStateOf<MosaicDraft?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var entryUnavailable by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableIntStateOf(0) }
    var habitTitle by remember { mutableStateOf<String?>(null) }
    var activeDraftId by rememberSaveable { mutableStateOf(draftKey ?: MosaicStore.draftId(day, habitId, entryId)) }
    var photos by remember { mutableStateOf<List<MosaicEditPhoto>>(emptyList()) }
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    var incoming by remember { mutableStateOf<PhotoImport?>(null) }
    val importing = incoming != null && draft != null
    // A draft found on disk is already the person's; leaving asks whether to keep it.
    var restored by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }
    var draftSaveFailed by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    var isRedating by remember { mutableStateOf(false) }
    var autosaveJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var error by remember { mutableStateOf<MosaicSaveException.Reason?>(null) }
    var adjusting by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }
    var moodMenu by remember { mutableStateOf(false) }
    // The mood the record already has; the draft itself holds only a mood the person chose here.
    var recordMood by remember { mutableStateOf<Int?>(null) }
    // When an existing record was written, for the title; a new one has no time yet.
    var recordedAt by remember { mutableStateOf<String?>(null) }
    // The photo full screen in its own proportions, to read back a page of homework or notes.
    var viewingPhoto by remember { mutableStateOf(false) }
    val textFocus = remember { FocusRequester() }

    suspend fun loadDraft() {
        val id = activeDraftId
        // 专注心得在进程重建或从每日草稿继续时也必须校验原账号归属。
        if (io.github.nanomuse.focus.FocusReflectionDrafts.isReflectionDraft(id) &&
            (todoStore == null || !io.github.nanomuse.focus.FocusReflectionDrafts.belongsToOwner(id, todoStore.ownerKey))) {
            lifecycleOwner.withStarted { onClose() }
            return
        }
        val row = entryId?.let { store.entryRow(it) }
        if (entryId != null && (row == null || row.entry.deletedAt != null)) {
            entryUnavailable = true
            return
        }
        val habit = habitId?.let { store.habit(it) }
        val found = store.draft(id)
        val snapshot = store.photosForEdit(found, entryId)
        taskLoadFailed = false
        try {
            val links = if (entryId != null) todoStore?.entryLinks(entryId).orEmpty() else emptyList()
            savedTaskTitles = links.associate { it.taskId to it.title }
            savedFocusLinks = if (entryId != null) focusStore?.entryLinks(entryId).orEmpty() else emptyList()
            focusRecords = focusStore?.sessions().orEmpty()
            // A session deleted after the draft was kept can no longer be linked or unticked in the
            // picker; left in the selection it makes every save and autosave of this draft fail.
            val linkable = focusRecords.filter { it.status == "finished" && it.mode != "break" }.map { it.id }.toSet() +
                savedFocusLinks.map { it.sessionId }
            focusSelections = if (found != null) focusStore?.draftLinks(id).orEmpty().filter { it in linkable }
                else savedFocusLinks.map { it.sessionId }
            taskSelections = if (found != null) todoStore?.draftLinks(id).orEmpty() else links.map { link ->
                TodoSelection(link.taskId, todoStore?.task(link.taskId)?.revision ?: -1)
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { taskLoadFailed = true }
        habitTitle = habit?.title ?: row?.entry?.habitTitle
        recordedAt = row?.entry?.let(formats::recordedAt)
        recordMood = row?.entry?.mood
        val loadedDraft = found ?: if (row != null) {
            val e = row.entry
            MosaicDraft(
                id = id, day = e.day, habitId = e.habitId, entryId = e.id, text = e.text,
                mediaId = e.mediaId, stagedPath = null, shape = e.shape,
                focusX = e.focusX, focusY = e.focusY, zoom = e.zoom,
                markDone = e.habitId?.let { store.habitDone(it, e.day) } ?: false,
                mood = null, mutationId = e.mutationId, updatedAt = System.currentTimeMillis(),
            )
        } else {
            MosaicDraft(
                id = id, day = day, habitId = habitId, entryId = null, text = "",
                mediaId = null, stagedPath = null, shape = habit?.shape ?: MosaicShape.ROUNDED.id,
                focusX = MosaicCrop.DEFAULT_FOCUS_X, focusY = MosaicCrop.DEFAULT_FOCUS_Y, zoom = 1f,
                markDone = habit != null, mood = null,
                mutationId = UUID.randomUUID().toString(), updatedAt = System.currentTimeMillis(),
            )
        }
        restored = found != null
        photos = snapshot
        if (selected < 0 && initialPhotoId != null) selected = snapshot.indexOfFirst { it.mediaId == initialPhotoId }
        selected = selected.coerceIn(0, snapshot.lastIndex.coerceAtLeast(0))
        draft = loadedDraft
    }
    LaunchedEffect(loadAttempt) {
        loadFailed = false
        loadFailed = !runStoreCall(context) { loadDraft() }
    }
    // The draft follows every change, half a second after the last one.
    LaunchedEffect(draft, photos, taskSelections, focusSelections, dirty, saving, isRedating) {
        if (saving || isRedating || !dirty) return@LaunchedEffect
        autosaveJob = coroutineContext.job
        val current = draft ?: return@LaunchedEffect
        val snapshot = photos
        delay(DRAFT_DELAY_MS)
        if (saving || isRedating || taskLoadFailed || !editorOperation.isCurrent()) return@LaunchedEffect
        try {
            val updated = current.copy(updatedAt = System.currentTimeMillis())
            if (todoStore != null && isTaskOwnerCurrent) {
                store.putDraftWithTasks(updated, taskSelections, todoStore, focusSelections, focusStore, photos = snapshot)
            } else if (todoStore == null && taskSelections.isEmpty()) {
                store.putDraft(updated, snapshot)
            }
            draftSaveFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            draftSaveFailed = true
        }
    }

    fun update(change: (MosaicDraft) -> MosaicDraft): Boolean {
        if (saving || isRedating || !editorOperation.isCurrent()) return false
        val current = draft ?: return false
        draft = change(current)
        dirty = true
        return true
    }

    fun changePhotos(next: List<MosaicEditPhoto>, focus: Int) {
        val first = next.firstOrNull()
        val coverChanged = photos.firstOrNull()?.file != first?.file || photos.firstOrNull()?.mediaId != first?.mediaId
        val accepted = update { d ->
            val projected = d.copy(mediaId = first?.mediaId, stagedPath = first?.stagedPath)
            if (coverChanged) projected.copy(focusX = MosaicCrop.DEFAULT_FOCUS_X, focusY = MosaicCrop.DEFAULT_FOCUS_Y, zoom = 1f)
            else projected
        }
        if (!accepted) return
        photos = next
        selected = focus.coerceIn(0, next.lastIndex.coerceAtLeast(0))
        adjusting = false
        error = null
    }

    // 恢复后的选图结果可能先于草稿到达，等草稿就绪后再处理。
    val loaded = draft != null
    LaunchedEffect(loaded, incoming) {
        val request = incoming ?: return@LaunchedEffect
        if (!loaded) return@LaunchedEffect
        photoError = null
        try {
            // 逐张解码，一张导入失败不丢弃同批成功的照片。
            val firstNew = photos.size
            for (uri in request.uris) {
                if (!editorOperation.isCurrent()) break
                try {
                    val staged = MosaicPhotoImport.stage(context, uri, store.draftsDir)
                    val added = MosaicEditPhoto(null, File(staged.path))
                    if (request.replace && selected in photos.indices) {
                        val replacement = added.copy(tagIds = photos[selected].tagIds)
                        changePhotos(photos.toMutableList().apply { this[selected] = replacement }, selected)
                    } else {
                        changePhotos(photos + added, firstNew)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    photoError = R.string.nm_mosaic_photo_failed
                }
            }
        } finally {
            request.cleanup?.delete()
            incoming = null
        }
    }

    // The camera as the chat composer drives it: our own file, and the file (not the result code) says whether a photo came back.
    var pendingCamera by rememberSaveable { mutableStateOf<String?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        SessionActivityTracker.setCameraSuppressActive(false)
        val file = pendingCamera?.let(::File)
        pendingCamera = null
        if (file != null && file.length() > 0) incoming = PhotoImport(listOf(Uri.fromFile(file)), cleanup = file) else file?.delete()
    }
    fun launchCamera() {
        val (uri, file) = runCatching { createCameraOutputUri(context) }.getOrElse {
            Toast.makeText(context, R.string.nm_mosaic_camera_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        pendingCamera = file.absolutePath
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        SessionActivityTracker.setCameraSuppressActive(true)
        runCatching { cameraLauncher.launch(intent) }.onFailure {
            SessionActivityTracker.setCameraSuppressActive(false)
            pendingCamera = null
            file.delete()
            Toast.makeText(context, R.string.nm_mosaic_camera_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else Toast.makeText(context, R.string.nm_mosaic_camera_denied, Toast.LENGTH_SHORT).show()
    }
    val canEditPhotos = !saving && !isRedating && !importing && editorOperation.isCurrent()
    fun takePhoto() {
        if (!canEditPhotos) return
        photoError = null
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) launchCamera() else permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    val albumLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) incoming = PhotoImport(uris)
    }
    val replaceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) incoming = PhotoImport(listOf(uri), replace = true)
    }
    fun pickPhoto(replace: Boolean = false) {
        if (!canEditPhotos) return
        photoError = null
        runCatching {
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            if (replace) replaceLauncher.launch(request) else albumLauncher.launch(request)
        }.onFailure { photoError = R.string.nm_mosaic_photo_picker_failed }
    }

    // The way in the person tapped on the day page, once; a restored draft that has a photo skips it.
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(loaded) {
        if (!loaded || started) return@LaunchedEffect
        started = true
        val hasPhoto = photos.isNotEmpty()
        when (source) {
            MosaicEditSource.CAMERA -> if (!hasPhoto) takePhoto()
            MosaicEditSource.ALBUM -> if (!hasPhoto) pickPhoto()
            MosaicEditSource.TEXT -> runCatching { textFocus.requestFocus() }
            MosaicEditSource.NONE -> Unit
        }
    }

    fun leave() {
        if (saving || isRedating || importing) return
        if (dirty || restored) leaving = true else onClose()
    }
    // Back is held while a save runs: popping here would leave the save to close whatever is underneath.
    BackHandler { leave() }

    fun save() {
        val current = draft ?: return
        if (saving || isRedating || importing) return
        val snapshot = photos
        saving = true
        error = null
        coroutines.launch {
            try {
                autosaveJob?.cancelAndJoin()
                editorOperation.requireCurrent()
                check(!taskLoadFailed && (todoStore == null || isTaskOwnerCurrent)) { "Reopen this editor in the current account" }
                val saved = if (todoStore != null) {
                    store.saveWithTasks(current, LocalDate.now(), taskSelections, todoStore, focusSelections, focusStore, photos = snapshot)
                } else store.save(current, LocalDate.now(), snapshot)
                draftSaveFailed = false
                // 保存成功即终止草稿生命周期，导航退场动画期间不能重新自动保存。
                dirty = false
                restored = false
                // 等窗口恢复后再次核验事务凭证，避免旧编辑器关闭新档案的页面。
                lifecycleOwner.withStarted {
                    if (editorOperation.isCurrent()) {
                        if (!fromGallery) MosaicUi.requestDay(saved?.day ?: current.day, editorOperation)
                        if (saved != null && current.entryId == null && io.github.nanomuse.focus.FocusReflectionDrafts.isReflectionDraft(current.id)) {
                            MosaicUi.savedReflection.value = MosaicUi.SavedReflection(saved.id, saved.day, editorOperation)
                        } else {
                            Toast.makeText(context, if (saved == null) R.string.nm_mosaic_marked_done else R.string.nm_mosaic_saved, Toast.LENGTH_SHORT).show()
                        }
                        onClose()
                    }
                }
            } catch (e: MosaicSaveException) {
                e.photoIndex?.let { selected = it; adjusting = false }
                error = e.reason
                saving = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = MosaicSaveException.Reason.DATABASE
                saving = false
            }
        }
    }

    val current = draft
    val photo = photos.getOrNull(selected)
    val date = LocalDate.ofEpochDay(current?.day ?: day)
    Scaffold(
        containerColor = ChatColors.background,
        topBar = {
            MuseTopAppBar(
                title = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            stringResource(if (entryId == null) R.string.nm_mosaic_editor_title else R.string.nm_mosaic_editor_title_edit),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            formats.monthDay.format(date) + (habitTitle?.let { " · $it" } ?: "") + (recordedAt?.let { " · $it" } ?: ""),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    TextButton(onClick = { leave() }, enabled = !saving && !isRedating && !importing) {
                        Text(stringResource(android.R.string.cancel), color = MaterialTheme.colorScheme.onSurface)
                    }
                },
                disc = false,
            )
        },
    ) { padding ->
        if (current == null) {
            Box(Modifier.padding(padding).fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                when {
                    loadFailed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.nm_mosaic_load_failed), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { loadAttempt++ }) { Text(stringResource(R.string.nm_mosaic_retry)) }
                    }
                    entryUnavailable -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.nm_mosaic_entry_unavailable), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = onClose) { Text(stringResource(android.R.string.ok)) }
                    }
                    else -> CircularProgressIndicator()
                }
            }
            return@Scaffold
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                val side = min(maxWidth, 320.dp)
                val sidePx = with(LocalDensity.current) { side.roundToPx() }
                if (photo != null) {
                    val image = key(photo.file) { rememberMosaicBitmap(photo.file, sidePx * 2) }
                    val viewLabel = stringResource(R.string.nm_mosaic_photo_view)
                    Canvas(
                        Modifier
                            .size(side)
                            .clip(if (selected == 0) CloudShape else RoundedCornerShape(20.dp))
                            .background(MuseTones.fill)
                            .then(if (adjusting || image == null || importing) Modifier else Modifier.clickable(onClickLabel = viewLabel) { viewingPhoto = true })
                            .pointerInput(adjusting, image, canEditPhotos) {
                                val bitmap = image ?: return@pointerInput
                                if (!adjusting || !canEditPhotos) return@pointerInput
                                detectTransformGestures { _, pan, gestureZoom, _ ->
                                    update { d ->
                                        val z = (d.zoom * gestureZoom).coerceIn(1f, MosaicCrop.MAX_ZOOM)
                                        val (fx, fy) = MosaicCrop.drag(
                                            bitmap.width, bitmap.height, size.width.toFloat(), size.height.toFloat(),
                                            d.focusX, d.focusY, z, pan.x, pan.y,
                                        )
                                        d.copy(focusX = fx, focusY = fy, zoom = z)
                                    }
                                }
                            },
                    ) {
                        if (image != null) {
                            if (selected == 0) drawCropped(image, current.focusX, current.focusY, current.zoom)
                            else drawCropped(image, MosaicCrop.DEFAULT_FOCUS_X, MosaicCrop.DEFAULT_FOCUS_Y, 1f)
                        }
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.width(side).heightIn(min = side).clip(RoundedCornerShape(24.dp)).background(MuseTones.fill).padding(20.dp),
                    ) {
                        if (importing) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(10.dp))
                            Text(stringResource(R.string.nm_mosaic_photo_importing), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text(
                                stringResource(photoError ?: R.string.nm_mosaic_photo_hint),
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = if (photoError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(14.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PhotoButton(Icons.Outlined.PhotoCamera, stringResource(R.string.nm_mosaic_action_camera)) { takePhoto() }
                                PhotoButton(Icons.Outlined.Image, stringResource(R.string.nm_mosaic_action_album)) { pickPhoto() }
                            }
                        }
                    }
                }
            }

            if (photo != null) {
                MosaicPhotoStrip(photos, selected, canEditPhotos) { index ->
                    selected = index
                    adjusting = false
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    TextButton(onClick = { pickPhoto() }, enabled = canEditPhotos) { Text(stringResource(R.string.nm_mosaic_photo_add)) }
                    TextButton(onClick = { takePhoto() }, enabled = canEditPhotos) { Text(stringResource(R.string.nm_mosaic_action_camera)) }
                    TextButton(onClick = { pickPhoto(replace = true) }, enabled = canEditPhotos) { Text(stringResource(R.string.nm_mosaic_photo_replace)) }
                    TextButton(enabled = canEditPhotos, onClick = {
                        changePhotos(photos.filterIndexed { i, _ -> i != selected }, selected)
                    }) { Text(stringResource(R.string.nm_mosaic_photo_remove)) }
                }
                if (importing) Text(stringResource(R.string.nm_mosaic_photo_importing), modifier = Modifier.padding(horizontal = 20.dp))
                key(photo.file, photo.mediaId) {
                    MosaicPhotoLabels(store, photo.tagIds, canEditPhotos) { ids ->
                        changePhotos(photos.toMutableList().apply { this[selected] = photo.copy(tagIds = ids) }, selected)
                    }
                }
                photoError?.let { message ->
                    Text(stringResource(message), fontSize = 13.sp, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 20.dp))
                }
            }

            if (photo != null && selected == 0) {
                MuseRow(
                    title = stringResource(R.string.nm_mosaic_adjust),
                    onClick = { if (canEditPhotos) adjusting = !adjusting },
                    chevron = !adjusting,
                )
                if (adjusting) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp)) {
                        Text(
                            stringResource(R.string.nm_mosaic_crop_hint),
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            update { it.copy(focusX = MosaicCrop.DEFAULT_FOCUS_X, focusY = MosaicCrop.DEFAULT_FOCUS_Y, zoom = 1f) }
                        }) { Text(stringResource(R.string.nm_mosaic_crop_reset)) }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.nm_mosaic_text_label),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                enabled = !saving && !isRedating,
                value = current.text,
                onValueChange = { text -> update { it.copy(text = text.take(TEXT_MAX)) } },
                placeholder = { Text(stringResource(R.string.nm_mosaic_text_hint), color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)) },
                minLines = 3,
                maxLines = 8,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = MuseTones.action, unfocusedBorderColor = MuseTones.hairline),
                supportingText = {
                    Text(
                        stringResource(R.string.nm_mosaic_text_count, current.text.length, TEXT_MAX),
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).focusRequester(textFocus),
            )

            if (todoStore != null && isTaskOwnerCurrent && !taskLoadFailed) {
                TodoMosaicPicker(
                    tasks = availableTasks, selections = taskSelections, savedTitles = savedTaskTitles,
                    defaultCompletionDay = current.day, enabled = !saving && !isRedating,
                    onChange = { selection -> taskSelections = selection; dirty = true },
                )
            }
            if (todoStore != null && focusStore != null && isTaskOwnerCurrent && !taskLoadFailed) {
                io.github.nanomuse.ui.focus.FocusMosaicPicker(focusRecords, focusSelections, savedFocusLinks,
                    current.day, !saving && !isRedating) { focusSelections = it; dirty = true }
            }
            if (taskLoadFailed || (todoStore != null && !isTaskOwnerCurrent)) {
                Text(stringResource(R.string.nm_todo_unavailable), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 20.dp))
            }

            val title = habitTitle
            if (current.habitId != null && title != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = current.markDone, role = Role.Checkbox) { checked -> update { it.copy(markDone = checked) } }
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 8.dp),
                ) {
                    Checkbox(
                        checked = current.markDone,
                        onCheckedChange = null,
                        colors = CheckboxDefaults.colors(checkedColor = MuseTones.action),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.nm_mosaic_mark_habit, title), fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }

            Box {
                val shownMood = when (current.mood) {
                    null -> recordMood
                    MosaicStore.MOOD_CLEARED -> null
                    else -> current.mood
                }
                MuseRow(
                    title = stringResource(R.string.nm_mosaic_mood),
                    value = stringResource(shownMood?.let { moodLabel(it) } ?: R.string.nm_mosaic_mood_none),
                    onClick = { if (!saving && !isRedating) moodMenu = true },
                )
                DropdownMenu(expanded = moodMenu, onDismissRequest = { moodMenu = false }) {
                    (1..5).forEach { level ->
                        DropdownMenuItem(
                            text = { Text(stringResource(moodLabel(level))) },
                            // the energy the record will show for it
                            trailingIcon = { MosaicEnergy(level) },
                            onClick = {
                                moodMenu = false
                                update { it.copy(mood = level) }
                            },
                        )
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.nm_mosaic_mood_none)) }, onClick = {
                        moodMenu = false
                        update { it.copy(mood = MosaicStore.MOOD_CLEARED) }
                    })
                }
            }
            MuseRow(
                title = stringResource(R.string.nm_mosaic_date),
                value = formats.day.format(date),
                onClick = { if (canEditPhotos && !taskLoadFailed) pickingDate = true },
            )

            if (draftSaveFailed) {
                Text(stringResource(R.string.nm_mosaic_err_action), fontSize = 13.sp, lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            }
            error?.let { reason ->
                Text(
                    stringResource(
                        when (reason) {
                            MosaicSaveException.Reason.EMPTY -> R.string.nm_mosaic_err_empty
                            MosaicSaveException.Reason.FUTURE -> R.string.nm_mosaic_err_future
                            MosaicSaveException.Reason.PHOTO_MISSING -> R.string.nm_mosaic_err_photo_missing
                            MosaicSaveException.Reason.STORAGE -> R.string.nm_mosaic_err_storage
                            MosaicSaveException.Reason.DATABASE -> R.string.nm_mosaic_err_database
                            MosaicSaveException.Reason.TASK_CONFLICT -> R.string.nm_todo_refresh_selection
                        },
                    ),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }

            Spacer(Modifier.height(14.dp))
            val canSave = canEditPhotos && !taskLoadFailed &&
                (todoStore == null || isTaskOwnerCurrent) &&
                (current.text.isNotBlank() || photos.isNotEmpty() || taskSelections.isNotEmpty() || focusSelections.isNotEmpty() || (current.markDone && current.habitId != null && current.entryId == null))
            Button(
                onClick = { save() },
                enabled = canSave,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MuseTones.action,
                    contentColor = Color.White,
                    disabledContainerColor = MuseTones.action.copy(alpha = 0.5f),
                    disabledContentColor = Color.White,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(50.dp),
            ) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.nm_mosaic_save_entry), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Text(
                stringResource(R.string.nm_mosaic_saved_locally),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (entryId != null) {
                TextButton(
                    onClick = { confirmDelete = true },
                    enabled = canEditPhotos,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp),
                ) { Text(stringResource(R.string.nm_mosaic_delete_entry), color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    val fullPhoto = photo?.file
    if (viewingPhoto && fullPhoto != null) {
        FullscreenImageViewer(model = fullPhoto, onDismiss = { viewingPhoto = false })
    }
    if (pickingDate && current != null) {
        MosaicDatePicker(
            initial = date,
            today = today,
            latest = today,
            onPick = { picked ->
                val newDay = picked.toEpochDay()
                val before = draft
                if (before != null && newDay != before.day && canEditPhotos && !taskLoadFailed) {
                    val snapshot = photos
                    isRedating = true
                    coroutines.launch {
                        try {
                            autosaveJob?.cancelAndJoin()
                            editorOperation.requireCurrent()
                            val moved = if (todoStore != null) {
                                check(isTaskOwnerCurrent)
                                store.putDraftWithTasks(before, taskSelections, todoStore, focusSelections, focusStore,
                                    photos = snapshot, newDay = newDay)
                            } else store.redate(before, newDay, snapshot)
                            activeDraftId = moved.id
                            draftSaveFailed = false
                            draft = moved
                            dirty = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = MosaicSaveException.Reason.DATABASE
                        } finally { isRedating = false }
                    }
                }
            },
            onDismiss = { pickingDate = false },
        )
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.nm_mosaic_leave_title)) },
            text = { Text(stringResource(R.string.nm_mosaic_leave_body)) },
            confirmButton = {
                TextButton(onClick = {
                    leaving = false
                    val keep = draft
                    saving = true
                    coroutines.launch {
                        try {
                            autosaveJob?.cancelAndJoin()
                            val kept = keep == null || !dirty || runStoreCall(context) {
                                editorOperation.requireCurrent()
                                check(!taskLoadFailed && (todoStore == null || isTaskOwnerCurrent))
                                val updated = keep.copy(updatedAt = System.currentTimeMillis())
                                if (todoStore != null) {
                                    store.putDraftWithTasks(updated, taskSelections, todoStore, focusSelections, focusStore, photos = photos)
                                } else store.putDraft(updated, photos)
                            }
                            if (kept && editorOperation.isCurrent()) {
                                dirty = false
                                onClose()
                            }
                        } finally { saving = false }
                    }
                }) { Text(stringResource(R.string.nm_mosaic_keep)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    leaving = false
                    val drop = draft
                    saving = true // stops the pending autosave from writing the draft back
                    coroutines.launch {
                        try {
                            autosaveJob?.cancelAndJoin()
                            // 账号已切换时只关闭旧编辑器，不删除其他身份的持久草稿。
                            val discarded = !editorOperation.isCurrent() || drop == null || runStoreCall(context) {
                                if (todoStore != null) AccountData.withTodoOwnerMutation(todoStore.ownerKey, todoStore.ownerEpoch) {
                                    store.discardDraft(drop, photos)
                                } else store.discardDraft(drop, photos)
                            }
                            if (discarded) {
                                dirty = false
                                restored = false
                                onClose()
                            }
                        } finally { saving = false }
                    }
                }) { Text(stringResource(R.string.nm_mosaic_discard), color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    if (confirmDelete && entryId != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.nm_mosaic_delete_title)) },
            text = { Text(stringResource(R.string.nm_mosaic_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    saving = true
                    coroutines.launch {
                        // The route's day is where the record is saved; an unsaved date change does not count.
                        try {
                            autosaveJob?.cancelAndJoin()
                            val deleted = runStoreCall(context) {
                                editorOperation.requireCurrent()
                                if (todoStore != null) AccountData.withTodoOwnerMutation(todoStore.ownerKey, todoStore.ownerEpoch) {
                                    store.delete(entryId, photos)
                                } else store.delete(entryId, photos)
                            }
                            if (deleted && editorOperation.isCurrent()) {
                                dirty = false
                                restored = false
                                if (fromGallery) {
                                    onGalleryDeleted(entryId)
                                } else {
                                    MosaicUi.requestDay(day, editorOperation)
                                    MosaicUi.deleted.value = entryId to day
                                }
                                onClose()
                            }
                        } finally { saving = false }
                    }
                }) { Text(stringResource(R.string.nm_mosaic_menu_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun PhotoButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = MuseTones.surface, modifier = Modifier.heightIn(min = 48.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

private fun moodLabel(level: Int): Int = when (level) {
    1 -> R.string.nm_mosaic_mood_1
    2 -> R.string.nm_mosaic_mood_2
    3 -> R.string.nm_mosaic_mood_3
    4 -> R.string.nm_mosaic_mood_4
    else -> R.string.nm_mosaic_mood_5
}

private const val TEXT_MAX = 2000
private const val DRAFT_DELAY_MS = 400L
