package io.github.nanomuse.widget

import android.content.Context
import android.widget.RemoteViews
import com.openminis.app.R
import io.github.nanomuse.mosaic.MosaicDatabase
import io.github.nanomuse.ui.mosaic.MosaicEditSource
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** 桌面只显示日期和已保存的条数，草稿、照片、心得留在编辑器内。 */
internal object MosaicWidget {
    /** 记录入口只传操作类型，跨午夜时按点击当天建档。 */
    suspend fun render(context: Context, id: Int, owner: String): RemoteViews {
        val date = LocalDate.now()
        val day = date.toEpochDay()
        val count = MosaicDatabase.get(context).dao().observeRecordCounts(day, day + 1)
            .first().firstOrNull()?.entryCount ?: 0
        val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(context.resources.configuration.locales[0])
        fun open(source: MosaicEditSource) = WidgetLinks.open(context, id, owner, WidgetTarget.MOSAIC, source.name)
        return RemoteViews(context.packageName, R.layout.nm_mosaic_widget).apply {
            setTextViewText(R.id.mosaic_date, date.format(dateFormat))
            setTextViewText(R.id.mosaic_count, context.resources.getQuantityString(R.plurals.nm_mosaic_entries, count, count))
            setOnClickPendingIntent(R.id.mosaic_open, open(MosaicEditSource.NONE))
            setOnClickPendingIntent(R.id.mosaic_note, open(MosaicEditSource.TEXT))
            setOnClickPendingIntent(R.id.mosaic_camera, open(MosaicEditSource.CAMERA))
            setOnClickPendingIntent(R.id.mosaic_album, open(MosaicEditSource.ALBUM))
        }
    }
}
