package top.yogiczy.mytv.core.data.repositories.iptv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import top.yogiczy.mytv.core.data.R
import top.yogiczy.mytv.core.data.entities.channel.ChannelGroupList
import top.yogiczy.mytv.core.data.entities.iptvsource.IptvSource
import top.yogiczy.mytv.core.data.network.HttpException
import top.yogiczy.mytv.core.data.network.request
import top.yogiczy.mytv.core.data.repositories.FileCacheRepository
import top.yogiczy.mytv.core.data.repositories.iptv.parser.IptvParser
import top.yogiczy.mytv.core.data.repositories.iptv.parser.IptvParser.ChannelItem.Companion.toChannelGroupList
import top.yogiczy.mytv.core.data.repositories.iptv.parser.TxtIptvParser
import top.yogiczy.mytv.core.data.utils.Globals
import top.yogiczy.mytv.core.data.utils.Logger
import kotlin.time.measureTimedValue

/**
 * 直播源数据获取
 */
class IptvRepository(private val source: IptvSource) :
    FileCacheRepository(source.cacheFileName("json")) {

    private val log = Logger.create("IptvRepository")
    private val rawRepository = IptvRawRepository(source)

    private fun isExpired(lastModified: Long, cacheTime: Long): Boolean {
        val timeout =
            System.currentTimeMillis() - lastModified >= (if (source.isLocal) Long.MAX_VALUE else cacheTime)
        val rawChanged = lastModified < rawRepository.lastModified()

        return timeout || rawChanged
    }

    private suspend fun refresh(
        transform: suspend ((List<IptvParser.ChannelItem>) -> List<IptvParser.ChannelItem>) = { it -> it },
    ): String {
        val raw = rawRepository.getRaw()
        val parser = IptvParser.instances.first { it.isSupport(source.url, raw) }

        log.d("开始解析直播源（${source.name}）...")
        return measureTimedValue {
            val list = parser.parse(raw)
            val merged = mergeExtraChannels(list)
            Globals.json.encodeToString(withContext(Dispatchers.Default) {
                runCatching { transform(merged) }
                    .getOrDefault(merged)
                    .toChannelGroupList()
            })
        }.let {
            log.i("解析直播源（${source.name}）完成", null, it.duration)
            it.value
        }
    }

    /**
     * 合并内置的附加频道（raw/extra_channels.txt）
     *
     * 远端直播源里缺的频道（如澳门分组）在本地补齐，不依赖源站更新。
     * 同名频道以远端源为准，只补远端没有的，避免覆盖源里的多线路配置。
     */
    private suspend fun mergeExtraChannels(
        channelList: List<IptvParser.ChannelItem>,
    ): List<IptvParser.ChannelItem> {
        val extras = loadExtraChannels()
        if (extras.isEmpty()) return channelList

        val existsNames = channelList.map { it.name }.toHashSet()
        val appendList = extras.filter { it.name !in existsNames }

        if (appendList.isNotEmpty()) {
            log.i("合并内置附加频道：${appendList.size}个（${appendList.map { it.groupName }.distinct()}）")
        }

        return channelList + appendList
    }

    private suspend fun loadExtraChannels(): List<IptvParser.ChannelItem> =
        withContext(Dispatchers.IO) {
            runCatching {
                val text = Globals.resources
                    .openRawResource(R.raw.extra_channels)
                    .bufferedReader()
                    .use { it.readText() }

                TxtIptvParser().parse(text)
            }.getOrElse {
                log.w("加载内置附加频道失败：${it.message}")
                emptyList()
            }
        }

    private suspend fun transform(channelList: List<IptvParser.ChannelItem>): List<IptvParser.ChannelItem> =
        withContext(Dispatchers.IO) {
            if (source.transformJs.isNullOrBlank()) return@withContext channelList

            val context = org.mozilla.javascript.Context.enter()
            context.optimizationLevel = -1
            val result = runCatching {
                val scope = context.initStandardObjects()
                context.evaluateString(
                    scope, """
                    (function() {
                        var channelList = ${Globals.json.encodeToString(channelList)};
                        ${source.transformJs}
                        return JSON.stringify(main(channelList));
                    })();
                    """.trimIndent(), "JavaScript", 1, null
                ) as String
            }
            org.mozilla.javascript.Context.exit()

            if (result.isFailure) {
                log.e("转换直播源（${source.name}）错误: ${result.exceptionOrNull()}")
            }

            if (result.isSuccess) Globals.json.decodeFromString(result.getOrNull()!!)
            else channelList
        }

    /**
     * 只读本地缓存，不判断是否过期
     *
     * 给「先用旧数据点亮界面、再后台更新」用：缓存过期时不必让用户对着加载遮罩
     * 干等一次网络请求，尤其直播源有多个回退通道，最坏情况要等十几秒。
     */
    suspend fun getCachedChannelGroupList(): ChannelGroupList? =
        runCatching {
            getCacheData()?.takeIf { it.isNotBlank() }?.let { decode(it) }
        }.onFailure {
            log.w("读取直播源缓存失败：${it.message}")
        }.getOrNull()

    /**
     * 强制刷新直播源（忽略缓存有效期），成功后写回缓存
     */
    suspend fun refreshChannelGroupList(): ChannelGroupList =
        decode(getOrRefresh({ _, _ -> true }) { refresh { transform(it) } })

    /**
     * 获取直播源分组列表
     */
    suspend fun getChannelGroupList(cacheTime: Long): ChannelGroupList {
        try {
            val json = getOrRefresh({ lastModified, _ -> isExpired(lastModified, cacheTime) }) {
                refresh { transform(it) }
            }

            return decode(json)
        } catch (ex: Exception) {
            // 拉取或解析失败时回退到上一次的结果，避免源站异常导致完全无法进入播放界面
            val stale = runCatching { getCacheData() }.getOrNull()
            val groupList = stale?.let { runCatching { decode(it) }.getOrNull() }

            if (groupList != null) {
                log.w("加载直播源（${source.name}）失败，回退本地缓存: ${ex.message}")
                return groupList
            }

            log.e("加载直播源（${source.name}）失败", ex)
            throw ex
        }
    }

    private fun decode(json: String): ChannelGroupList {
        val (groupList, duration) = measureTimedValue {
            Globals.json.decodeFromString<ChannelGroupList>(json)
        }
        log.i("加载直播源（${source.name}）：${groupList.size}个分组，${groupList.sumOf { it.channelList.size }}个频道: $duration")
        return groupList
    }

    suspend fun getEpgUrl(): String? {
        return runCatching {
            val sourceData = rawRepository.getRaw(Long.MAX_VALUE)
            val parser = IptvParser.instances.first { it.isSupport(source.url, sourceData) }
            parser.getEpgUrl(sourceData)
        }.getOrNull()
    }

    override suspend fun clearCache() {
        rawRepository.clearCache()
        super.clearCache()
    }

    companion object {
        suspend fun clearAllCache() = withContext(Dispatchers.IO) {
            IptvSource.cacheDir.deleteRecursively()
        }
    }
}

private class IptvRawRepository(private val source: IptvSource) : FileCacheRepository(
    if (source.isLocal) source.url else source.cacheFileName("txt"),
    source.isLocal,
) {

    private val log = Logger.create("IptvRawRepository")

    /** 候选地址：主通道在前，备用通道依次在后 */
    private fun candidateUrls() = (listOf(source.url) + source.extraUrls)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    suspend fun getRaw(cacheTime: Long = 0): String {
        return getOrRefresh(if (source.isLocal) Long.MAX_VALUE else cacheTime) {
            val urls = candidateUrls()
            var lastException: Exception? = null
            var content: String? = null

            for ((index, url) in urls.withIndex()) {
                try {
                    log.d("获取直播源（${index + 1}/${urls.size}）: $url")

                    // 加时间戳防中间层缓存，直播源每天在变，拿到旧表等于没拿到
                    val requestUrl = buildString {
                        append(url)
                        append(if (url.contains("?")) "&" else "?")
                        append("t=")
                        append(System.currentTimeMillis())
                    }
                    val body = requestUrl.request { it.string() } ?: ""
                    if (body.isBlank()) throw HttpException("返回内容为空", null)

                    if (index > 0) log.i("直播源已切换到第 ${index + 1} 个通道：$url")
                    content = body
                    break
                } catch (ex: Exception) {
                    log.w("直播源通道 ${index + 1}/${urls.size} 失败：$url（${ex.message}）")
                    lastException = ex
                }
            }

            content ?: run {
                log.e(
                    "获取直播源（${source.name}）失败：${urls.size} 个通道均不可用",
                    lastException ?: HttpException("获取直播源失败，请检查网络连接", null),
                )
                throw HttpException("获取直播源失败，请检查网络连接", lastException)
            }
        }
    }

    override suspend fun clearCache() {
        if (source.isLocal) return
        super.clearCache()
    }
}