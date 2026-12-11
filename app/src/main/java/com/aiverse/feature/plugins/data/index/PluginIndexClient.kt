package com.aiverse.feature.plugins.data.index

import android.content.Context
import com.aiverse.feature.plugins.data.PluginStoreSettingsRepository
import com.aiverse.feature.plugins.domain.SemVer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.Serializable
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request

/** 用户主动取消下载：属于预期流程，不当作失败展示，也不触发换镜像重试。 */
class PluginDownloadCancelledException : IOException("插件下载已取消")

data class PluginIndexSnapshot(
    val index: PluginIndexDocument,
    val stale: Boolean,
    val fetchedAt: Long
)

data class PluginReleaseAsset(
    val version: String,
    val name: String,
    val url: String,
    val size: Long
)

/** 商店图标的本地缓存条目：文件本身可用，[isFresh] 表示还在有效期内。 */
data class PluginLogoCacheEntry(
    val file: File,
    val isFresh: Boolean
)

data class DownloadedPluginPackage(
    val file: File,
    val asset: PluginReleaseAsset
)

class PluginIndexException(message: String, cause: Throwable? = null) : IOException(message, cause)

class NoMatchingReleaseException(message: String) : IOException(message)

/**
 * 插件索引客户端：拉取 / 缓存 / 校验索引，并解析 Release 资产、下载插件包。
 *
 * 网络客户端复用 `AgentModule` 提供的共享 [OkHttpClient]（覆盖对话、SSE 等），
 * 此处再克隆一份独立超时与关闭缓存，避免互相影响。
 *
 * 索引、包下载与仓库查询的镜像前缀都从 [PluginStoreSettingsRepository] 读取（与插件商店设置一致）：
 * 默认走 CDN，失败依次回退备用节点与直连；镜像留空时直连。
 * 索引也走镜像，但代理常把错误页以 200 返回，因此每个候选地址都要解析成功才算命中。
 */
@Singleton
class PluginIndexClient @Inject constructor(
    @param:ApplicationContext private val context: Context,
    client: OkHttpClient,
    private val storeSettingsRepository: PluginStoreSettingsRepository
) {
    private val http = client.newBuilder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        // 不设 callTimeout 总超时：插件包可达 6MB 以上，国内慢网下持续有数据流就不该被一刀切中断；
        // 停滞由 readTimeout 判定。与 ApkDownloader 的超时约定保持一致。
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .cache(null)
        .build()

    // 下载可取消：OkHttp 的阻塞读不响应协程取消，只能由调用方显式置位并 cancel 当前 Call。
    private val downloadCancelled = AtomicBoolean(false)
    @Volatile private var activeDownloadCall: Call? = null

    private val cacheRoot = File(context.filesDir, "plugin-index-cache")
    private val logoCacheRoot = File(context.cacheDir, "plugin-store-icons")
    private val logoLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    private val hostAppVersion: SemVer? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName?.let(SemVer::parse)
    }.getOrNull()

    /** 只读磁盘缓存（不联网）：商店页先铺缓存再拉网络，避免每次冷启动都空等一轮。 */
    suspend fun readCachedIndex(source: PluginIndexSource): PluginIndexSnapshot? = withContext(Dispatchers.IO) {
        val file = cacheFile(source)
        val index = readCache(file) ?: return@withContext null
        PluginIndexSnapshot(index, stale = true, fetchedAt = file.lastModified())
    }

    suspend fun fetchIndex(source: PluginIndexSource, forceRefresh: Boolean = false): PluginIndexSnapshot =
        withContext(Dispatchers.IO) {
            val cached = cacheFile(source)
            // 一小时内的索引直接复用，避免每次进商店都打一遍 GitHub。
            if (!forceRefresh && isIndexCacheFresh(source.lastFetchedAt, System.currentTimeMillis())) {
                readCache(cached)?.let { index ->
                    return@withContext PluginIndexSnapshot(index, stale = true, fetchedAt = source.lastFetchedAt)
                }
            }
            // 镜像与直连按顺序尝试：返回 2xx 但内容是错误页时，解析失败也算这一路没命中。
            var lastError: IOException? = null
            for (url in mirrorCandidates(source.indexUrl)) {
                try {
                    val bytes = getBytes(url, MAX_INDEX_BYTES, noCache = forceRefresh)
                    val index = PluginIndexParser.parse(bytes)
                    writeCache(cached, bytes)
                    return@withContext PluginIndexSnapshot(index, stale = false, fetchedAt = System.currentTimeMillis())
                } catch (e: IOException) {
                    lastError = e
                }
            }
            val error = lastError ?: IOException("索引地址为空")
            if (forceRefresh) throw error
            val fallback = readCache(cached) ?: throw error
            PluginIndexSnapshot(fallback, stale = true, fetchedAt = cached.lastModified())
        }

    /** 商店图标：读本地缓存；[PluginLogoCacheEntry.isFresh] 为 false 时由调用方决定要不要刷新。 */
    suspend fun readPluginLogoCache(url: String): PluginLogoCacheEntry? = withContext(Dispatchers.IO) {
        logoCacheFile(url)?.let(::logoCacheEntry)
    }

    /**
     * 商店图标：缓存未过期直接返回；过期或缺失才回源，下载失败仍返回旧图。
     * 图标 URL 里没有内容指纹，只能靠这条时间戳兜底，否则换了图客户端永远看不到。
     */
    suspend fun refreshPluginLogo(url: String): PluginLogoCacheEntry? = withContext(Dispatchers.IO) {
        val file = logoCacheFile(url) ?: return@withContext null
        val lock = logoLocks.computeIfAbsent(url) { Mutex() }
        lock.withLock {
            logoCacheEntry(file)?.takeIf { it.isFresh } ?: run {
                try {
                    downloadLogo(url, file)
                } catch (e: IOException) {
                    return@withLock logoCacheEntry(file)
                }
                logoCacheEntry(file)
            }
        }
    }

    fun isCompatible(plugin: PluginIndexPlugin): Boolean {
        val minimum = plugin.minAppVersion?.let { SemVer.parse(it) ?: return false } ?: return true
        val current = hostAppVersion ?: return true
        // 开发 / RC 构建按同一 major.minor.patch 的正式版看待；
        // 最低版本本身是预发布时，仍按完整版本比较。
        val comparable = if (minimum.preRelease.isEmpty()) {
            SemVer(current.major, current.minor, current.patch)
        } else {
            current
        }
        return comparable >= minimum
    }

    /**
     * 读取设置里的镜像前缀，生成「用户镜像 → 备用节点 → 直连」的候选地址列表。
     * 镜像留空（[PluginStoreSettingsRepository.mirrorPrefix] 返回 null）时只返回直连地址。
     */
    private suspend fun mirrorCandidates(url: String): List<String> {
        val mirror = storeSettingsRepository.downloadMirror.first()
        val prefix = PluginStoreSettingsRepository.mirrorPrefix(mirror) ?: return listOf(url)
        val altPrefix = PluginStoreSettingsRepository.mirrorPrefix(
            PluginStoreSettingsRepository.ALT_DOWNLOAD_MIRROR
        )!!
        return listOf("$prefix/$url", "$altPrefix/$url", url)
    }

    /**
     * 解析插件对应的插件包，按三层依次尝试，前一层命中就不再往下走：
     *
     * 1. **直链**（`package_url`）：商店直接把包托管在 raw 地址，跳过所有仓库查询。
     * 2. **GitHub Releases**：AiCode 插件生态的约定——作者仓库没有 `packages/` 目录，
     *    而是把包作为 release asset 发布，asset 名同样是 `{id}_{version}.zip`。
     *    tag 格式各家不同（`plugin/{id}/{version}`、`v{version}`、`{version}` 都有），
     *    因此**不解析 tag**，只按 asset 文件名匹配，三种格式天然都能命中。
     * 3. **仓库 `packages/` 目录**：AiVerse 自有约定，文件名 `{id}_{version}.zip`。
     *    version 为空时取最高版本；有 version 时精确查找。
     *
     * 三层都未命中时抛 [NoMatchingReleaseException]，由调用方映射为「未找到可安装的插件版本」。
     */
    /** 解析结果的内存缓存：同一插件短时间内重复安装/更新检查不再打 GitHub API。 */
    private data class CachedRelease(val asset: PluginReleaseAsset, val expiresAt: Long)

    private val releaseCache = java.util.concurrent.ConcurrentHashMap<String, CachedRelease>()

    private fun releaseCacheKey(plugin: PluginIndexPlugin): String =
        listOf(
            plugin.repository,
            plugin.id,
            plugin.version.orEmpty(),
            plugin.packageUrl.orEmpty()
        ).joinToString("|")

    /**
     * 详情页打开时先跑一遍解析，把结果放进缓存；用户点安装时通常直接命中，
     * 「解析中」一闪而过。失败不抛出，等真正安装时再报错。
     */
    suspend fun prefetchRelease(plugin: PluginIndexPlugin) {
        runCatching { resolveRelease(plugin) }
    }

    suspend fun resolveRelease(plugin: PluginIndexPlugin): PluginReleaseAsset = withContext(Dispatchers.IO) {
        val key = releaseCacheKey(plugin)
        releaseCache[key]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return@withContext it.asset }
        val asset = resolveReleaseUncached(plugin)
        releaseCache[key] = CachedRelease(asset, System.currentTimeMillis() + RELEASE_CACHE_TTL_MS)
        asset
    }

    private suspend fun resolveReleaseUncached(plugin: PluginIndexPlugin): PluginReleaseAsset = withContext(Dispatchers.IO) {
        // ① 商店直接托管包时按直链下载，不依赖作者仓库/改名跳转。
        plugin.packageUrl?.takeIf { it.isNotBlank() }?.let { direct ->
            return@withContext PluginReleaseAsset(
                version = plugin.version.orEmpty(),
                name = "${plugin.id}_${plugin.version ?: "latest"}.zip",
                url = direct,
                // 直链在索引里不带大小，下载时按上限约束
                size = 0L
            )
        }
        val (owner, repo) = parseGitHubRepo(plugin.repository)
            ?: throw NoMatchingReleaseException("不是 GitHub 仓库: ${plugin.repository}")
        val expectedName = plugin.version?.let { assetName(plugin.id, it) }
        // ② AiCode 生态：包在 GitHub Releases 的 asset 里。
        resolveFromReleases(plugin, owner, repo, expectedName)?.let { return@withContext it }
        // ③ AiVerse 约定：包在仓库 main 分支的 packages/ 目录。
        resolveFromPackages(plugin, owner, repo, expectedName)
    }

    /**
     * 从 GitHub Releases 的 asset 里找插件包（AiCode 插件生态的发布方式）。
     *
     * 一次拉 `per_page=100` 全量 release 在本地按 asset 名过滤，比逐个 release 查 assets
     * 省掉 N 次请求；找不到返回 null，交给下一层 [resolveFromPackages] 继续尝试。
     *
     * 下载地址用 asset 自带的 `browser_download_url`，**不能自己拼**：AiCode 的 tag 含斜杠
     * （`plugin/vue-language/1.0.0`），实际 URL 是多段路径，`rawUrl()` 那种单段拼接会拼错。
     */
    private suspend fun resolveFromReleases(
        plugin: PluginIndexPlugin,
        owner: String,
        repo: String,
        expectedName: String?
    ): PluginReleaseAsset? {
        val releases = runCatching {
            apiGet<List<GitHubRelease>>(
                mirrorCandidates("$GITHUB_API/repos/$owner/$repo/releases?per_page=$MAX_RELEASES")
            )
        }.getOrNull() ?: return null
        // 草稿 release 的 asset 对外不可下载，预先排除。
        val assets = releases.asSequence()
            .filterNot { it.draft }
            .flatMap { it.assets.asSequence() }
            .filter { it.name.endsWith(".zip") }
            .toList()
        if (assets.isEmpty()) return null
        val matched = when {
            expectedName != null -> assets.firstOrNull { it.name == expectedName }
            else -> assets
                .mapNotNull { asset ->
                    val version = assetVersion(plugin.id, asset.name) ?: return@mapNotNull null
                    asset to version
                }
                .maxByOrNull { SemVer.parse(it.second) ?: SemVer(0, 0, 0) }
                ?.let { it.first }
        } ?: return null
        val version = expectedName?.let { plugin.version!! } ?: assetVersion(plugin.id, matched.name)!!
        return PluginReleaseAsset(
            version = version,
            name = matched.name,
            url = matched.browserDownloadUrl,
            size = matched.size
        )
    }

    /** 从仓库 main 分支的 `packages/` 目录找插件包（AiVerse 自有约定）。 */
    private suspend fun resolveFromPackages(
        plugin: PluginIndexPlugin,
        owner: String,
        repo: String,
        expectedName: String?
    ): PluginReleaseAsset {
        val listing = apiGet<List<GitHubContent>>(
            mirrorCandidates("$GITHUB_API/repos/$owner/$repo/contents/$PACKAGES_DIR?ref=$DEFAULT_BRANCH")
        )
        val candidates = listing.filter { it.type == "file" && it.name.endsWith(".zip") }
        val matched = when {
            expectedName != null -> candidates.firstOrNull { it.name == expectedName }
            else -> candidates
                .mapNotNull { content ->
                    val version = assetVersion(plugin.id, content.name) ?: return@mapNotNull null
                    content to version
                }
                .maxByOrNull { SemVer.parse(it.second) ?: SemVer(0, 0, 0) }
                ?.let { it.first }
        } ?: throw NoMatchingReleaseException("未找到插件包: ${expectedName ?: "${plugin.id}_*.zip"}")
        val version = expectedName?.let { plugin.version!! } ?: assetVersion(plugin.id, matched.name)!!
        return PluginReleaseAsset(
            version = version,
            name = matched.name,
            url = rawUrl(owner, repo, matched.path),
            size = matched.size
        )
    }

    /** 取消正在进行的包下载；没有下载时是空操作（下次 download 会自动复位）。 */
    fun cancelActiveDownload() {
        downloadCancelled.set(true)
        activeDownloadCall?.cancel()
    }

    /** [onProgress] 默认 no-op，保证 share / updateAll 等既有调用点零改动。 */
    suspend fun download(
        asset: PluginReleaseAsset,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): DownloadedPluginPackage = withContext(Dispatchers.IO) {
        downloadCancelled.set(false)
        if (asset.size > MAX_ARCHIVE_BYTES) {
            throw PluginIndexException("资产超过上限: ${asset.size}")
        }
        // 直链包（package_url）不带大小，size=0 时按上限约束；常规包按声明大小精确校验。
        val maxBytes = if (asset.size > 0) asset.size else MAX_ARCHIVE_BYTES
        val bytes = getBytes(
            mirrorCandidates(asset.url),
            maxBytes,
            noCache = true,
            expectedSize = asset.size.takeIf { it > 0 },
            expectZip = true,
            onProgress = onProgress
        )
        val file = File(context.cacheDir, "plugin-${sha256(bytes).take(16)}.zip")
        file.writeBytes(bytes)
        DownloadedPluginPackage(file, asset)
    }

    private fun assetName(id: String, version: String): String = "${id}_$version.zip"

    private fun assetVersion(id: String, name: String): String? {
        val prefix = "${id}_"
        if (!name.startsWith(prefix) || !name.endsWith(".zip")) return null
        val version = name.removePrefix(prefix).removeSuffix(".zip")
        return version.takeIf { !it.startsWith("v") && SemVer.parse(it) != null }
    }

    private fun parseGitHubRepo(repository: String): Pair<String, String>? {
        val uri = runCatching { URI(repository) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host != "github.com") return null
        val segments = uri.path.trim('/').split('/')
        if (segments.size != 2 || segments.any { it.isBlank() }) return null
        return segments[0] to segments[1].removeSuffix(".git")
    }

    private inline fun <reified T> apiGet(url: String): T = apiGet(listOf(url))

    /** 按顺序尝试多个地址（镜像优先，直连兜底），全部失败抛最后一个地址的异常。 */
    private inline fun <reified T> apiGet(urls: List<String>): T {
        require(urls.isNotEmpty())
        var lastError: IOException? = null
        for (url in urls) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "aiverse-plugin-index")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .build()
            try {
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw NoMatchingReleaseException("GitHub 请求失败: HTTP ${response.code}")
                    }
                    val body = response.body?.string() ?: throw NoMatchingReleaseException("GitHub 响应为空")
                    return try {
                        PluginIndexJson.decodeFromString<T>(body)
                    } catch (e: Exception) {
                        throw NoMatchingReleaseException("GitHub 响应解析失败")
                    }
                }
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: NoMatchingReleaseException("所有地址均失败")
    }

    private fun getBytes(
        url: String,
        maxBytes: Long,
        noCache: Boolean,
        expectedSize: Long? = null,
        expectZip: Boolean = false,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): ByteArray = getBytes(listOf(url), maxBytes, noCache, expectedSize, expectZip, onProgress)

    /**
     * 按顺序尝试 [urls]（首个常为镜像地址，其后为备用节点与直连），第一个成功的返回；
     * 全部失败则抛最后一个地址的异常。镜像返回 HTML 错误页或非 2xx 时状态码不为成功，
     * 自然落到下一个地址，与 [ApkDownloader] 的多地址回退约定一致。
     */
    private fun getBytes(
        urls: List<String>,
        maxBytes: Long,
        noCache: Boolean,
        expectedSize: Long? = null,
        expectZip: Boolean = false,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): ByteArray {
        require(urls.isNotEmpty())
        var lastError: IOException? = null
        for (url in urls) {
            try {
                return getBytesSingle(url, maxBytes, noCache, expectedSize, expectZip, onProgress)
            } catch (e: PluginDownloadCancelledException) {
                throw e
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw lastError ?: IOException("所有地址均失败")
    }

    private fun getBytesSingle(
        url: String,
        maxBytes: Long,
        noCache: Boolean,
        expectedSize: Long? = null,
        expectZip: Boolean = false,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): ByteArray {
        val builder = Request.Builder().url(url).header("User-Agent", "aiverse-plugin-index")
        if (noCache) builder.cacheControl(CacheControl.Builder().noCache().build())
        val call = http.newCall(builder.build())
        activeDownloadCall = call
        try {
            return readResponse(call, url, maxBytes, expectedSize, expectZip, onProgress)
        } finally {
            activeDownloadCall = null
        }
    }

    private fun readResponse(
        call: Call,
        url: String,
        maxBytes: Long,
        expectedSize: Long?,
        expectZip: Boolean,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): ByteArray = call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}: $url")
            val body = response.body ?: throw IOException("空响应: $url")
            val declared = body.contentLength()
            // declared == -1 表示长度未知（chunked，或 gzip 被 OkHttp 透明解压后长度不可知），
            // 此时不能拿长度与下载字节比对，仅靠魔数（包下载场景）与上层解析兜底。
            if (declared > maxBytes) throw PluginIndexException("响应超过大小限制: $url")
            if (expectedSize != null && declared > 0 && declared != expectedSize) {
                throw IOException("响应大小 $declared 与声明 $expectedSize 不一致")
            }
            // 分母未知（declared<=0 且无 expectedSize）时为 0，节流回调统一上报 (0, 0) 让 UI 显示 0%。
            val total = if (declared > 0) declared else expectedSize ?: 0L
            fun notifyProgress(bytes: Long) {
                if (total > 0) onProgress(bytes, total) else onProgress(0, 0)
            }
            val stream = body.byteStream()
            val output = java.io.ByteArrayOutputStream(if (declared in 1..maxBytes) declared.toInt() else 8192)
            val buffer = ByteArray(64 * 1024)
            // 每个地址独立计数，换地址重试不会跨地址累积导致百分比虚高。
            var downloaded = 0L
            var lastNotify = 0L
            notifyProgress(downloaded)
            while (true) {
                if (downloadCancelled.get()) throw PluginDownloadCancelledException()
                val read = stream.read(buffer)
                if (read < 0) break
                downloaded += read
                if (downloaded > maxBytes) throw PluginIndexException("响应超过大小限制: $url")
                output.write(buffer, 0, read)
                val now = System.currentTimeMillis()
                if (now - lastNotify >= PROGRESS_INTERVAL_MS) {
                    lastNotify = now
                    notifyProgress(downloaded)
                }
            }
            // 完整性校验：慢网下代理/连接可能在传完前提前关闭，流以 -1 收尾却只拿到半截数据。
            // 不拦下来的话，残缺字节会被当成成功包写盘，再被解压层误报「不是有效 ZIP」。
            // 取得到可信长度就必须与之一致；不一致视为该地址失败，换下一个镜像重试。
            val expectedLength = expectedSize ?: if (declared > 0) declared else null
            if (expectedLength != null && downloaded != expectedLength) {
                throw IOException("响应大小 $downloaded 与声明 $expectedLength 不一致: $url")
            }
            val bytes = output.toByteArray()
            if (expectZip && !isZipMagic(bytes)) {
                throw IOException("响应不是有效的 ZIP 压缩包: $url")
            }
            // 下载完成强制到 100%（分母未知时也保证 UI 走满）。
            onProgress(downloaded, downloaded)
            return bytes
        }

    /** 识别普通归档 / 空归档(EOCD) / 分卷压缩三种 ZIP 头魔数（`PK\x03\x04`、`PK\x05\x06`、`PK\x07\x08`）。 */
    private fun isZipMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) return false
        return (bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) ||
            (bytes[2] == 0x05.toByte() && bytes[3] == 0x06.toByte()) ||
            (bytes[2] == 0x07.toByte() && bytes[3] == 0x08.toByte())
    }

    private fun isIndexCacheFresh(lastFetchedAt: Long, now: Long): Boolean =
        lastFetchedAt > 0L && now - lastFetchedAt < INDEX_CACHE_TTL_MS

    private fun logoCacheFile(url: String): File? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host.isNullOrBlank()) return null
        return File(logoCacheRoot, sha256(url.toByteArray(Charsets.UTF_8)) + ".img")
    }

    /** 读缓存条目：位图解不出来就删掉重来；超过有效期标记为过期但不删，弱网时还能先垫着。 */
    private fun logoCacheEntry(file: File): PluginLogoCacheEntry? {
        if (!file.isFile || file.length() == 0L) return null
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { android.graphics.BitmapFactory.decodeFile(file.absolutePath, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            file.delete()
            return null
        }
        val fresh = System.currentTimeMillis() - file.lastModified() < LOGO_CACHE_TTL_MS
        return PluginLogoCacheEntry(file = file, isFresh = fresh)
    }

    private suspend fun downloadLogo(url: String, file: File) {
        val bytes = getBytes(accelerated(url), MAX_LOGO_BYTES, noCache = true)
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("插件图标格式无效")
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) throw IOException("无法写入插件图标缓存")
        } finally {
            temp.delete()
        }
    }

    /** 单个地址的镜像加速形态：取候选列表的第一个，其余回退由 [mirrorCandidates] 负责。 */
    private suspend fun accelerated(url: String): String = mirrorCandidates(url).first()

    private fun cacheFile(source: PluginIndexSource): File = File(File(cacheRoot, source.id), "index.json")

    private fun writeCache(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeBytes(bytes)
        temp.renameTo(file)
    }

    private fun readCache(file: File): PluginIndexDocument? {
        if (!file.isFile) return null
        return runCatching { PluginIndexParser.parse(file.readBytes()) }.getOrNull()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Serializable
    private data class GitHubContent(
        val name: String,
        val path: String,
        val type: String,
        val size: Long = 0
    )

    /**
     * GitHub Release（只声明用得到的字段）。
     *
     * `draft` 必须显式读：草稿 release 的 asset 对外不可下载，混进候选会拿到 404。
     * `prerelease` 不排除：AiCode 生态里有插件只在预发布里发包，排除反而找不到。
     */
    @Serializable
    private data class GitHubRelease(
        @SerialName("tag_name") val tagName: String = "",
        val draft: Boolean = false,
        val assets: List<GitHubAsset> = emptyList()
    )

    /** Release 里的 asset；`browser_download_url` 已含完整多段路径，直接拿来下载。 */
    @Serializable
    private data class GitHubAsset(
        val name: String,
        @SerialName("browser_download_url") val browserDownloadUrl: String,
        val size: Long = 0
    )

    private fun rawUrl(owner: String, repo: String, path: String): String =
        "$GITHUB_RAW/$owner/$repo/$DEFAULT_BRANCH/$path"

    private companion object {
        const val GITHUB_API = "https://api.github.com"
        const val GITHUB_RAW = "https://raw.githubusercontent.com"
        const val DEFAULT_BRANCH = "main"
        const val PACKAGES_DIR = "packages"

        /** 进度回调节流间隔，与 ApkDownloader 保持一致。 */
        const val PROGRESS_INTERVAL_MS = 100L
        /** 索引缓存有效期：一小时内重复进商店不再打网络。 */
        const val INDEX_CACHE_TTL_MS = 60L * 60 * 1000
        /** 商店图标本地缓存有效期：过期的先垫旧图，再异步回源。 */
        const val LOGO_CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        /** 单张商店图标上限，与包内图标同一量级即可。 */
        const val MAX_LOGO_BYTES = 1L * 1024 * 1024

        /** Release 回退时一次拉取的 release 数量上限；100 是 GitHub 单页最大允许值。 */
        const val MAX_RELEASES = 100

        /** 解析结果缓存有效期：期间重复点安装 / 检查更新不再请求 GitHub。 */
        const val RELEASE_CACHE_TTL_MS = 5 * 60 * 1000L
        const val MAX_INDEX_BYTES = 2L * 1024 * 1024
        /** 与 [com.aiverse.feature.plugins.data.PluginPackageReader.Limits.maxArchiveBytes] 保持一致。 */
        const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
    }
}
