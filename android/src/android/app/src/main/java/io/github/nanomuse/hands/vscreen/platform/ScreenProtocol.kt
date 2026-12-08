package io.github.nanomuse.hands.vscreen.platform

import android.content.ComponentName
import android.os.IBinder
import android.os.Parcel

/** 创建结果的flags为Display.flags；requestedFlags单独保留，避免混淆两套位掩码。 */
data class ScreenInfo(
    val displayId: Int,
    val generation: Long,
    val flags: Int,
    val requestedFlags: Int,
    val width: Int,
    val height: Int,
    val density: Int,
    val removeMode: Int,
)

/** 仅返回副屏顶层任务，主屏任务只在服务内部用于冲突判断。 */
data class TopInfo(val taskId: Int, val component: ComponentName?, val displayId: Int) {
    val packageName: String? get() = component?.packageName
}

/** AI动作生成时保存的观察身份，不能在派发时替换成较新的租约或观察。 */
data class ScreenExpectation(
    val generation: Long,
    val epoch: Long,
    val taskId: Int,
    val component: ComponentName?,
)

/** 当前宿主连接、显示代际和动作观察点组成的有限协议头。 */
internal data class ScreenHeader(
    val host: IBinder,
    val runId: String,
    val displayId: Int,
    val generation: Long,
    val epoch: Long,
    val deadline: Long,
    val requestId: String,
    val observedTaskId: Int,
    val observedComponent: String?,
)

/** 同APK内使用的手写Binder协议，不暴露shell命令或默认显示操作。 */
internal object ScreenProtocol {
    const val DESCRIPTOR = "io.github.nanomuse.hands.vscreen.platform.v2"
    const val VERSION = 2
    const val HELLO = IBinder.FIRST_CALL_TRANSACTION
    const val CREATE = HELLO + 1
    const val LEASE = HELLO + 2
    const val OBSERVE = HELLO + 3
    const val LAUNCH = HELLO + 4
    const val TAP = HELLO + 5
    const val SWIPE = HELLO + 6
    const val KEY = HELLO + 7
    const val REVOKE = HELLO + 8
    const val RELEASE = HELLO + 9
    const val VALIDATE = HELLO + 10
    const val DESTROY = 16777115

    /** 写入每个会话操作必须携带的协议头。 */
    fun writeHeader(parcel: Parcel, header: ScreenHeader) = with(parcel) {
        writeStrongBinder(header.host)
        writeString(header.runId)
        writeInt(header.displayId)
        writeLong(header.generation)
        writeLong(header.epoch)
        writeLong(header.deadline)
        writeString(header.requestId)
        writeInt(header.observedTaskId)
        writeString(header.observedComponent)
    }

    /** 缺失字段直接拒绝，旧协议不能获得默认权限。 */
    fun readHeader(parcel: Parcel): ScreenHeader = with(parcel) {
        ScreenHeader(
            readStrongBinder() ?: throw ScreenFailure("INVALID_PROTOCOL"),
            readString() ?: throw ScreenFailure("INVALID_PROTOCOL"),
            readInt(), readLong(), readLong(), readLong(),
            readString() ?: throw ScreenFailure("INVALID_PROTOCOL"), readInt(), readString(),
        )
    }

    /** 写入新屏身份与实际能力。 */
    fun writeInfo(parcel: Parcel, info: ScreenInfo) = with(parcel) {
        writeInt(info.displayId); writeLong(info.generation); writeInt(info.flags)
        writeInt(info.requestedFlags); writeInt(info.width); writeInt(info.height)
        writeInt(info.density); writeInt(info.removeMode)
    }

    /** 读取新屏身份与实际能力。 */
    fun readInfo(parcel: Parcel): ScreenInfo = with(parcel) {
        ScreenInfo(readInt(), readLong(), readInt(), readInt(), readInt(), readInt(), readInt(), readInt())
    }

    /** 写入已经按displayId过滤的任务。 */
    fun writeTop(parcel: Parcel, top: TopInfo) = with(parcel) {
        writeInt(top.taskId); writeString(top.component?.flattenToString()); writeInt(top.displayId)
    }

    /** 读取副屏任务。 */
    fun readTop(parcel: Parcel): TopInfo = with(parcel) {
        TopInfo(readInt(), readString()?.let(ComponentName::unflattenFromString), readInt())
    }
}
