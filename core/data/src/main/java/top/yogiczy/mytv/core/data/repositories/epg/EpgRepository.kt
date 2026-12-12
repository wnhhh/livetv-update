package top.yogiczy.mytv.core.data.repositories.epg

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import top.yogiczy.mytv.core.data.entities.epg.Epg
import top.yogiczy.mytv.core.data.entities.epg.EpgList
import top.yogiczy.mytv.core.data.entities.epgsource.EpgSource
import top.yogiczy.mytv.core.data.network.HttpException
import top.yogiczy.mytv.core.data.network.request
import top.yogiczy.mytv.core.data.repositories.FileCacheRepository
import top.yogiczy.mytv.core.data.repositories.epg.fetcher.EpgFetcher
import top.yogiczy.mytv.core.data.utils.Globals
import top.yogiczy.mytv.core.data.utils.Logger
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.time.measureTimedValue

/**
 * 节目单获取
 */
class EpgRepository(private val source: EpgSource) :
    FileCacheRepository(source.cacheFileName("json")) {

    private val log = Logger.create("EpgRepository")

    private fun isExpired(lastModified: Long): Boolean {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        return dateFormat.format(System.currentTimeMillis()) != dateFormat.format(lastModified)
    }

    /**
     * 依次获取主源与附加源，合并为一个节目单列表
     * 排在前面的源优先（同名频道以先出现的为准）
     *
     * mirrors 为 true 时视为备用通道：只要有一个地址成功就停止，
     * 避免同一份内容被重复下载（1.8MB × 3 通道会白白多等一分多钟）。
     */
    private suspend fun refresh(): String {
        val urls = (listOf(source.url) + source.extraUrls)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val epgList = mutableListOf<Epg>()
        var lastException: Exception? = null

        for ((index, url) in urls.withIndex()) {
            try {
                val xml = EpgXmlRepository(
                    source.cacheFileName("xml", index, url),
                    source.name,
                    url,
                ).getXml()

                val list = EpgParser.fromXml(xml)
                log.i("节目单源 ${index + 1}/${urls.size} 获取成功（${source.name}）：${list.size}个频道")

                // 同一频道在多个源出现时，以先出现的源为准
                val existsNames = epgList.flatMap { it.channelList }.toHashSet()
                epgList += list.filter { epg -> epg.channelList.none { it in existsNames } }

                if (source.mirrors && epgList.isNotEmpty()) {
                    log.i("镜像模式：第 ${index + 1} 个通道已取得完整节目单，跳过剩余通道")
                    break
                }
            } catch (ex: Exception) {
                log.e("节目单源 ${index + 1}/${urls.size} 获取失败：$url", ex)
                lastException = ex
            }
        }

        if (epgList.isEmpty()) throw (lastException ?: Exception("获取节目单为空"))

        return Globals.json.encodeToString(EpgList(epgList))
    }

    /**
     * 获取节目单列表
     */
    suspend fun getEpgList(): EpgList = withContext(Dispatchers.Default) {
        try {
            val xmlJson = getOrRefresh({ lastModified, _ -> isExpired(lastModified) }) { refresh() }

            return@withContext Globals.json.decodeFromString<EpgList>(xmlJson).also { epgList ->
                log.i("加载节目单（${source.name}）：${epgList.size}个频道，${epgList.sumOf { it.programmeList.size }}个节目")
            }
        } catch (ex: Exception) {
            log.e("加载节目单（${source.name}）失败", ex)
            throw ex
        }
    }

    override suspend fun clearCache() {
        withContext(Dispatchers.IO) {
            val prefix = "epg_source_${source.hashCode().toUInt().toString(16)}"
            EpgSource.cacheDir.listFiles()
                ?.filter { it.name.startsWith(prefix) }
                ?.forEach { it.delete() }
        }
        super.clearCache()
    }

    /**
     * 本地节目单缓存距今多少小时，没有缓存时返回 Long.MAX_VALUE
     *
     * 只读缓存文件的修改时间，不发网络请求，后台循环里可以频繁调用。
     * 用来判断「节目单是不是已经太久没更新」，避免电视常年不关机时
     * 节目单一直停在几天前、还要等到设定的钟点才刷新。
     */
    fun cacheAgeHours(): Long {
        val ts = lastModified()
        if (ts <= 0L) return Long.MAX_VALUE
        return (System.currentTimeMillis() - ts) / 3_600_000L
    }

    companion object {
        suspend fun clearAllCache() = withContext(Dispatchers.IO) {
            EpgSource.cacheDir.deleteRecursively()
        }
    }
}

/**
 * 节目单xml获取
 */
private class EpgXmlRepository(
    cacheFileName: String,
    private val sourceName: String,
    private val sourceUrl: String,
) : FileCacheRepository(cacheFileName) {

    private val log = Logger.create("EpgXmlRepository")

    suspend fun getXml(): InputStream {
        return getOrRefreshInputStream(0) {
            log.i("开始获取节目单（$sourceName）xml: $sourceUrl")

            try {
                val t = measureTimedValue {
                    sourceUrl.request { response, request ->
                        val fetcher =
                            EpgFetcher.instances.first { it.isSupport(request.url.toString()) }
                        fetcher.fetch(response.body!!)
                    }
                }
                log.i("获取节目单（$sourceName）xml成功", null, t.duration)

                t.value
            } catch (ex: Exception) {
                log.e("获取节目单（$sourceName）xml失败", ex)
                throw HttpException("获取节目单xml失败，请检查网络连接", ex)
            }
        }
    }
}
