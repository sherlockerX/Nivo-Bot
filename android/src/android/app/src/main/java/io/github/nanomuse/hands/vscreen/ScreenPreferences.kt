package io.github.nanomuse.hands.vscreen

import android.content.Context

/** 沿用Hands偏好目录，应用授权由用户在原设置页明确选择。 */
object ScreenPreferences {
    private fun prefs(context: Context) = context.getSharedPreferences("nanomuse", Context.MODE_PRIVATE)

    /** 返回副本，避免调用方修改SharedPreferences内部集合。 */
    fun allowedPackages(context: Context): Set<String> =
        prefs(context).getStringSet("hands.vscreen.packages", emptySet()).orEmpty().toSet()

    /** 撤销授权时立即停止当前屏幕任务，旧观察不能继续操作。 */
    fun allowPackage(context: Context, packageName: String, allowed: Boolean) {
        val packages = allowedPackages(context).toMutableSet()
        if (allowed) packages.add(packageName) else packages.remove(packageName)
        prefs(context).edit().putStringSet("hands.vscreen.packages", packages).apply()
        if (!allowed) ScreenRuntime.stopAll()
    }

    /** 截图上传说明单独确认，不从旧无障碍授权推断。 */
    fun isDisclosureAccepted(context: Context): Boolean =
        prefs(context).getBoolean("hands.vscreen.disclosure", false)

    /** 仅由宿主设置界面更新截图数据流确认。 */
    fun acceptDisclosure(context: Context, accepted: Boolean) {
        prefs(context).edit().putBoolean("hands.vscreen.disclosure", accepted).apply()
        if (!accepted) ScreenRuntime.stopAll()
    }
}
