package io.github.nanomuse.bots

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/** 索引空间只记录供应商引用、地址和模型，不持久化密钥。 */
@Serializable
internal data class VectorSpace(val provider: String, val endpoint: String, val model: String)

/** 用户选择的原文段及本机数据库标识。 */
internal data class BotPart(val key: Long, val source: BotSource)

/** 小规模资料库使用单位向量点积，不要求安装原生扩展或运行独立数据库。 */
internal object BotVectors {
    /** 转为单位向量，拒绝服务返回的异常数据。 */
    fun normalize(values: FloatArray): FloatArray {
        require(values.size in 1..4096)
        val length = sqrt(values.sumOf { it.toDouble() * it })
        require(length.isFinite() && length > 0.0)
        return FloatArray(values.size) { (values[it] / length).toFloat() }
    }

    /** 两侧写入前均已归一化。 */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size)
        var score = 0f
        for (i in a.indices) score += a[i] * b[i]
        return score
    }

    /** 使用小端格式存储，避免文本化造成的体积膨胀。 */
    fun pack(values: FloatArray): ByteArray = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        .apply { asFloatBuffer().put(values) }.array()

    /** 读取前核对字节长度。 */
    fun unpack(bytes: ByteArray): FloatArray {
        require(bytes.size in 4..16384 && bytes.size % 4 == 0)
        val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(floats.remaining()).also { floats.get(it) }
    }

    /** 倒数排名融合，不直接比较两种量纲不同的分数。 */
    fun fuse(lexical: List<BotSource>, semantic: List<BotSource>): List<BotSource> {
        val scores = linkedMapOf<BotSource, Double>()
        for (ranking in listOf(lexical, semantic)) ranking.distinct().forEachIndexed { i, source ->
            scores[source] = scores.getOrDefault(source, 0.0) + 1.0 / (60 + i + 1)
        }
        return scores.keys.sortedByDescending { scores[it] }.take(5)
    }
}
