package io.github.nanomuse.bots

import com.openminis.app.data.model.ProviderCredential
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ProviderType
import com.openminis.app.data.repository.ProviderRepository
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.net.await
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** 兼容现有自建端点；只向用户确认的地址和模型发送文本，不跟随重定向。 */
internal class BotEmbeddings(private val providers: ProviderRepository, private val store: BotStore) {
    private val account = AccountData.captureOperation()

    /** 只列可使用密钥或明确免密的兼容提供商。 */
    fun options(): List<Pair<VectorSpace, String>> = providers.config.value.instances.mapNotNull { instance ->
        val endpoint = endpoint(instance) ?: return@mapNotNull null
        val model = providers.config.value.modelEntries.firstOrNull {
            it.providerInstanceId == instance.id && it.model.id.contains("embed", true)
        }?.model?.id.orEmpty()
        VectorSpace(instance.id, endpoint, model) to instance.label
    }

    private fun endpoint(instance: ProviderInstance): String? {
        if (!instance.isEnabled || instance.credentialType != ProviderCredential.apiKey ||
            instance.providerType !in setOf(ProviderType.openAI, ProviderType.openAIResponses)) return null
        val base = instance.effectiveBaseURL ?: "https://api.openai.com/v1"
        val url = base.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
        if (!url.isHttps && url.host !in setOf("localhost", "127.0.0.1", "::1")) return null
        if (providers.usableApiKey(instance) == null) return null
        return url.newBuilder().addPathSegment("embeddings").build().toString()
    }

    /** 重建只提交同批完整结果。 */
    suspend fun build(id: String, space: VectorSpace, report: (Int, Int) -> Unit) {
        val parts = store.vectorParts(id)
        require(parts.size in 1..1000)
        val vectors = mutableListOf<FloatArray>()
        report(0, parts.size)
        for (group in parts.chunked(8)) {
            vectors.addAll(embed(space, group.map { it.source.body }))
            report(vectors.size, parts.size)
        }
        currentCoroutineContext().ensureActive()
        store.replaceIndex(id, space, parts, vectors)
    }

    /** 检索失败保留词法结果并向界面返回降级标记。 */
    suspend fun retrieve(space: VectorSpace?, allowed: Set<String>, input: String): Pair<List<BotSource>, String> {
        val lexical = store.retrieve(allowed, input)
        if (space == null || allowed.isEmpty()) return lexical to ""
        return try {
            val docs = store.spaces().filter { it.key in allowed && it.value == space }.keys
            if (docs.isEmpty()) return lexical to "fallback"
            val vector = embed(space, listOf(input.take(2000))).single()
            val matches = store.nearest(space, docs, vector)
            BotVectors.fuse(lexical, matches) to space.model
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { lexical to "fallback" }
    }

    private suspend fun embed(space: VectorSpace, texts: List<String>): List<FloatArray> {
        account.requireCurrent()
        currentCoroutineContext().ensureActive()
        val instance = checkNotNull(providers.instance(space.provider))
        require(endpoint(instance) == space.endpoint && space.model.length in 1..200)
        val key = checkNotNull(providers.usableApiKey(instance))
        val body = JSONObject().put("model", space.model).put("input", JSONArray(texts)).put("encoding_format", "float")
        val request = Request.Builder().url(space.endpoint).apply {
            if (key.isNotEmpty()) header("Authorization", "Bearer $key")
        }.post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val call = client.newCall(request)
        val invalidate = account.onInvalidated { call.cancel() }
        return try {
            account.requireCurrent()
            call.await { response ->
                check(response.isSuccessful)
                val data = checkNotNull(response.body).source()
                check(!data.request(2_000_001L))
                parse(JSONObject(data.readUtf8()).getJSONArray("data"), texts.size)
            }
        } finally { invalidate.close() }
    }

    private fun parse(rows: JSONArray, count: Int): List<FloatArray> {
        require(rows.length() == count)
        val result = arrayOfNulls<FloatArray>(count)
        for (i in 0 until count) {
            val row = rows.getJSONObject(i)
            val index = row.getInt("index")
            require(index in result.indices && result[index] == null)
            val values = row.getJSONArray("embedding")
            require(values.length() in 1..4096)
            result[index] = BotVectors.normalize(FloatArray(values.length()) { values.getDouble(it).toFloat() })
        }
        return result.map { checkNotNull(it) }
    }

    private companion object {
        val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(20, TimeUnit.SECONDS).build()
        }
    }
}
