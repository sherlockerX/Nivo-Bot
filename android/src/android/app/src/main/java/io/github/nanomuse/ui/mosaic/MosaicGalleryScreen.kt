package io.github.nanomuse.ui.mosaic

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.openminis.app.R
import com.openminis.app.ui.components.FullscreenImageViewer
import io.github.nanomuse.mosaic.MosaicEditPhoto
import io.github.nanomuse.mosaic.MosaicGalleryPhoto
import io.github.nanomuse.mosaic.MosaicPhotoTag
import io.github.nanomuse.mosaic.MosaicStore
import io.github.nanomuse.ui.home.MuseTones
import io.github.nanomuse.ui.muse.MuseRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

/** 从每日碎片打开跨日期图库的导航路径。 */
const val ROUTE_MOSAIC_GALLERY = "nanomuse/mosaic/gallery"

/** 仅由打开编辑器的图库导航项接收的删除结果。 */
const val GALLERY_DELETED_ENTRY = "mosaic.gallery.deletedEntry"

/** 标签目录的当前加载结果和重新订阅入口，空列表表示目录已加载且没有标签。 */
private data class PhotoTagsState(
    val tags: List<MosaicPhotoTag>?,
    val failed: Boolean,
    val retry: () -> Unit,
)

/** 观察标签目录并在重试时重新订阅。 */
@Composable
private fun rememberPhotoTags(store: MosaicStore): PhotoTagsState {
    val context = LocalContext.current
    var attempt by remember(store) { mutableIntStateOf(0) }
    // 标签目录每次重试都先进入加载状态，首次收到数据即可显示。
    var tags by remember(store, attempt) { mutableStateOf<List<MosaicPhotoTag>?>(null) }
    var failed by remember(store, attempt) { mutableStateOf(false) }
    LaunchedEffect(store, attempt) {
        val isSuccessful = runStoreCall(context) {
            store.photoTags().collect { tags = it }
        }
        if (!isSuccessful) failed = true
    }
    return PhotoTagsState(tags, failed) { attempt++ }
}

/** 浏览已保存照片，按标签筛选，并在从编辑器返回时提供一次撤销机会。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MosaicGalleryScreen(
    results: SavedStateHandle,
    onClose: () -> Unit,
    onOpenEntry: (String) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { MosaicStore.get(context) }
    val scope = rememberCoroutineScope()
    var deleted by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(results) {
        results.getStateFlow<String?>(GALLERY_DELETED_ENTRY, null).collect { id ->
            if (id != null) {
                results.set<String?>(GALLERY_DELETED_ENTRY, null)
                deleted = id
            }
        }
    }
    LaunchedEffect(deleted) {
        if (deleted != null) {
            delay(UNDO_MS)
            deleted = null
        }
    }
    val formats = rememberMosaicFormats()
    val tagState = rememberPhotoTags(store)
    val tags = tagState.tags.orEmpty()
    var tagId by rememberSaveable { mutableStateOf<String?>(null) }
    var untagged by rememberSaveable { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<MosaicPhotoTag?>(null) }
    var viewer by remember { mutableStateOf<File?>(null) }
    var photoAttempt by rememberSaveable { mutableIntStateOf(0) }
    // 图库照片每次重试都先进入加载状态，首次收到数据即可显示。
    var photos by remember(tagId, untagged, photoAttempt) { mutableStateOf<List<MosaicGalleryPhoto>?>(null) }
    var failed by remember(tagId, untagged, photoAttempt) { mutableStateOf(false) }
    LaunchedEffect(tagId, untagged, photoAttempt) {
        val isSuccessful = runStoreCall(context) {
            store.galleryPhotos(tagId, untagged).collect { photos = it }
        }
        if (!isSuccessful) failed = true
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nm_mosaic_gallery_title)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.nm_mosaic_gallery_back))
                    }
                },
                actions = {
                    IconButton(onClick = { adding = true }) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.nm_mosaic_tag_add))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            deleted?.let { id ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.nm_mosaic_deleted), modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        deleted = null
                        scope.launch { runStoreCall(context) { store.restore(id) } }
                    }) { Text(stringResource(R.string.nm_mosaic_undo)) }
                }
            }
            if (tagState.failed) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.nm_mosaic_tag_load_failed), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = tagState.retry) { Text(stringResource(R.string.nm_mosaic_retry)) }
                }
            } else if (tagState.tags == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    TagFilterChip(stringResource(R.string.nm_mosaic_gallery_all), tagId == null && !untagged) {
                        tagId = null
                        untagged = false
                    }
                }
                item {
                    TagFilterChip(stringResource(R.string.nm_mosaic_uncategorized), untagged) {
                        tagId = null
                        untagged = true
                    }
                }
                items(tags.size, key = { tags[it].id }) { i ->
                    val tag = tags[i]
                    TagFilterChip("◇ ${tag.name}", tagId == tag.id) {
                        tagId = tag.id
                        untagged = false
                    }
                }
            }
            tags.firstOrNull { it.id == tagId }?.let { tag ->
                TextButton(onClick = { renaming = tag }, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text(stringResource(R.string.nm_mosaic_tag_rename))
                }
            }
            val list = photos
            if (failed || list.isNullOrEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    when {
                        failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.nm_mosaic_gallery_load_failed), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { photoAttempt++ }) {
                                Text(stringResource(R.string.nm_mosaic_retry))
                            }
                        }
                        list == null -> CircularProgressIndicator()
                        else -> Text(stringResource(R.string.nm_mosaic_gallery_empty))
                    }
                }
            } else key(tagId, untagged) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(132.dp),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(list, key = { "${it.entryId}:${it.mediaId}:${it.position}" }) { photo ->
                        val file = photo.path?.let(store::mediaFile)
                        val date = LocalDate.ofEpochDay(photo.day)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            PhotoThumb(file, 180.dp, stringResource(R.string.nm_mosaic_photo_view), Modifier.fillMaxWidth().aspectRatio(1f)) {
                                viewer = file
                            }
                            Text(formats.monthDay.format(date) + " · " + date.year, style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = 6.dp))
                            TextButton(onClick = {
                                onOpenEntry(mosaicEditRoute(photo.day, photo.habitId, photo.entryId, photoId = photo.mediaId, fromGallery = true))
                            }) { Text(stringResource(R.string.nm_mosaic_gallery_open)) }
                        }
                    }
                }
            }
        }
    }
    viewer?.let { FullscreenImageViewer(model = it, onDismiss = { viewer = null }) }
    if (adding || renaming != null) {
        TagNameDialog(store, tags, renaming, onClose = { adding = false; renaming = null })
    }
}

@Composable
private fun TagFilterChip(text: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.semantics { selected = active },
        shape = RoundedCornerShape(20.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun PhotoThumb(file: File?, side: Dp, label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { side.roundToPx() }
    var bitmap by remember(file, px) { mutableStateOf<ImageBitmap?>(null) }
    var loaded by remember(file, px) { mutableStateOf(false) }
    LaunchedEffect(file, px) {
        runStoreCall(context) { bitmap = file?.let { MosaicBitmaps.load(context, it, px) } }
        loaded = true
    }
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(MuseTones.fill).clickable(enabled = enabled, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) Image(image, label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (loaded) Text(stringResource(R.string.nm_mosaic_photo_missing), style = MaterialTheme.typography.labelSmall)
    }
}

/** 显示有序缩略图，选中照片只切换编辑目标，不改变封面。 */
@Composable
internal fun MosaicPhotoStrip(photos: List<MosaicEditPhoto>, index: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(index, photos.size) {
        if (index in photos.indices && state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
    }
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(photos.size) { i ->
            val active = i == index
            val frame = if (active) Modifier.border(2.dp, MuseTones.action, RoundedCornerShape(14.dp)) else Modifier
            PhotoThumb(
                photos[i].file, 68.dp, stringResource(R.string.nm_mosaic_photo_position, i + 1, photos.size),
                Modifier.size(72.dp).semantics { selected = active }.then(frame).padding(3.dp), enabled,
            ) { onSelect(i) }
        }
    }
}

/** 勾选标签只修改草稿中的当前照片，新建或重命名标签则立即更新共享目录。 */
@Composable
internal fun MosaicPhotoLabels(store: MosaicStore, ids: Set<String>, enabled: Boolean, onChange: (Set<String>) -> Unit) {
    val tagState = rememberPhotoTags(store)
    val tags = tagState.tags.orEmpty()
    var expanded by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<MosaicPhotoTag?>(null) }
    val summary = when {
        ids.isEmpty() -> stringResource(R.string.nm_mosaic_uncategorized)
        tagState.failed && !expanded -> stringResource(R.string.nm_mosaic_tag_load_failed)
        else -> tags.filter { it.id in ids }.joinToString { it.name }
    }
    MuseRow(
        title = stringResource(R.string.nm_mosaic_tag_assign),
        value = summary,
        onClick = { if (enabled) expanded = !expanded },
        chevron = !expanded,
    )
    if (expanded) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
            if (tagState.failed) {
                Text(stringResource(R.string.nm_mosaic_tag_load_failed), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = tagState.retry) { Text(stringResource(R.string.nm_mosaic_retry)) }
            } else if (tagState.tags == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                TextButton(onClick = { adding = true }, enabled = enabled) { Text(stringResource(R.string.nm_mosaic_tag_add)) }
                if (tags.isEmpty()) Text(stringResource(R.string.nm_mosaic_tag_empty))
                tags.forEach { tag ->
                    val checked = tag.id in ids
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).toggleable(checked, enabled, Role.Checkbox) {
                                onChange(if (it) ids + tag.id else ids - tag.id)
                            },
                        ) {
                            Checkbox(checked, onCheckedChange = null, enabled = enabled)
                            Text(tag.name, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                        }
                        TextButton(onClick = { renaming = tag }, enabled = enabled) { Text(stringResource(R.string.nm_mosaic_tag_rename)) }
                    }
                }
            }
        }
    }
    if (adding || renaming != null) {
        TagNameDialog(store, tags, renaming, onClose = { adding = false; renaming = null }, onCreated = { onChange(ids + it.id) })
    }
}

@Composable
private fun TagNameDialog(
    store: MosaicStore,
    tags: List<MosaicPhotoTag>,
    tag: MosaicPhotoTag?,
    onClose: () -> Unit,
    onCreated: (MosaicPhotoTag) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(tag) { mutableStateOf(tag?.name.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    val clean = name.trim()
    val duplicate = tags.any { it.id != tag?.id && it.name == clean }
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(stringResource(if (tag == null) R.string.nm_mosaic_tag_add else R.string.nm_mosaic_tag_rename)) },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it }, singleLine = true, enabled = !saving,
                label = { Text(stringResource(R.string.nm_mosaic_tag_name)) }, isError = duplicate || clean.isEmpty(),
                supportingText = {
                    when {
                        duplicate -> Text(stringResource(R.string.nm_mosaic_tag_duplicate))
                        clean.isEmpty() -> Text(stringResource(R.string.nm_mosaic_tag_name_required))
                    }
                },
            )
        },
        confirmButton = {
            TextButton(enabled = !saving && clean.isNotEmpty() && !duplicate, onClick = {
                saving = true
                scope.launch {
                    val saved = runStoreCall(context) {
                        if (tag == null) onCreated(store.createPhotoTag(clean)) else store.renamePhotoTag(tag.id, clean)
                    }
                    if (saved) onClose() else saving = false
                }
            }) { Text(stringResource(R.string.nm_mosaic_save)) }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !saving) { Text(stringResource(android.R.string.cancel)) } },
    )
}
