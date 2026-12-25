package io.github.nanomuse.identity

import android.content.Context
import com.openminis.app.R
import com.openminis.app.agent.SoulStore

/** 聊天以外使用的助手名称。通知无需读取或缩放宠物图片。 */
object NanoMuseIdentity {

    /** 默认助手随界面语言显示；缓存中的用户自定义昵称保持不变。 */
    fun name(context: Context): String {
        return AssistantIdentity.displayName(SoulStore.cachedMetadata.value.name, context.getString(R.string.nm_pet_dragon))
    }

    /** 昵称是否仍为当前语言下的默认名。 */
    fun hasDefaultName(context: Context): Boolean = name(context) == context.getString(R.string.nm_pet_dragon)
}
