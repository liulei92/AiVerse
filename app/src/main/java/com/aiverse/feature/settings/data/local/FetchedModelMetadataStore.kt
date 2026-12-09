package com.aiverse.feature.settings.data.local

import android.content.Context
import com.aiverse.core.util.FileLogger
import com.aiverse.feature.settings.domain.model.ModelMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 模型列表接口（`/v1/models`）自带的元数据持久存储。
 *
 * 背景（#576）：接口声明的上下文/能力此前只放在设置页 ViewModel 的内存里，运行期
 * `ModelMetadataService.resolve()` 读不到，App 重启后更是完全丢失，目录未收录的第三方模型
 * 于是回退到 128K 兜底，输入预算被封在 119808。
 *
 * 这里按提供商分组落盘，运行期 resolve 时叠加到「内置目录」之上、「用户自定义」之下，
 * 与 [CustomModelMetadataStore] 的分层口径保持一致。
 */
@Singleton
class FetchedModelMetadataStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    /** 进程内缓存：发送消息前每个 resolve 都会读，避免反复读盘 + 解析。 */
    @Volatile
    private var cached: Map<String, Map<String, ModelMetadata>>? = null

    suspend fun all(providerId: String): Map<String, ModelMetadata> = mutex.withLock {
        withContext(Dispatchers.IO) { read()[providerId].orEmpty() }
    }

    suspend fun get(providerId: String, model: String): ModelMetadata? =
        all(providerId)[model]

    suspend fun putAll(providerId: String, metadata: Map<String, ModelMetadata>) {
        if (providerId.isBlank() || metadata.isEmpty()) return
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val map = read().toMutableMap()
                // 设置页每次 resolveAll 都会带着内存里的 fetched 进来，值没变就不重复写盘。
                if (map[providerId] == metadata) return@withContext
                map[providerId] = metadata
                write(map)
            }
        }
    }

    /** 删除提供商时清掉它的接口元数据，避免残留脏数据。 */
    suspend fun removeProvider(providerId: String) {
        if (providerId.isBlank()) return
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val map = read().toMutableMap()
                if (map.remove(providerId) != null) {
                    write(map)
                }
            }
        }
    }

    private fun read(): Map<String, Map<String, ModelMetadata>> {
        cached?.let { return it }
        val f = file()
        val data = if (f.isFile) {
            runCatching {
                json.decodeFromString<Map<String, Map<String, ModelMetadata>>>(f.readText(Charsets.UTF_8))
            }.getOrElse {
                FileLogger.w(TAG, "读取接口模型元数据失败", it)
                emptyMap()
            }
        } else {
            emptyMap()
        }
        cached = data
        return data
    }

    private fun write(data: Map<String, Map<String, ModelMetadata>>) {
        runCatching {
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(json.encodeToString(data), Charsets.UTF_8)
            val target = file()
            if (target.isFile && !target.delete()) {
                tmp.delete()
                return@runCatching
            }
            if (!tmp.renameTo(target)) {
                FileLogger.w(TAG, "写入接口模型元数据失败：rename 未生效")
                tmp.delete()
                return@runCatching
            }
            cached = data
        }.onFailure { FileLogger.w(TAG, "写入接口模型元数据失败", it) }
    }

    private fun file(): File = File(context.filesDir, FILE_NAME)

    private companion object {
        const val TAG = "FetchedModelMetadataStore"
        const val FILE_NAME = "fetched_model_metadata.json"
    }
}
