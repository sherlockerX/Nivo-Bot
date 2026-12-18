package io.github.nanomuse.todo

import androidx.annotation.StringRes
import com.openminis.app.R

/** 在列表、分组卡片和桌面中以相同的文字表达四象限，避免仅靠颜色区分。 */
@StringRes
internal fun todoPriorityLabel(isImportant: Boolean, isUrgent: Boolean): Int = when {
    isImportant && isUrgent -> R.string.nm_todo_q1
    isImportant -> R.string.nm_todo_important
    isUrgent -> R.string.nm_todo_urgent
    else -> R.string.nm_widget_priority_normal
}
