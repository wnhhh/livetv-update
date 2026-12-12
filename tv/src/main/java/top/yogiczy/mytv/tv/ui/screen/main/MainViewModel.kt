package top.yogiczy.mytv.tv.ui.screen.main

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yogiczy.mytv.core.data.entities.channel.ChannelFavoriteList
import top.yogiczy.mytv.core.data.entities.channel.ChannelGroupList
import top.yogiczy.mytv.core.data.entities.channel.ChannelGroupList.Companion.channelList
import top.yogiczy.mytv.core.data.entities.channel.ChannelLineList
import top.yogiczy.mytv.core.data.entities.channel.ChannelList
import top.yogiczy.mytv.core.data.entities.epg.EpgList
import top.yogiczy.mytv.core.data.entities.epg.EpgList.Companion.match
import top.yogiczy.mytv.core.data.entities.epgsource.EpgSource
import top.yogiczy.mytv.core.data.entities.iptvsource.IptvSource
import top.yogiczy.mytv.core.data.network.HttpException
import top.yogiczy.mytv.core.data.repositories.epg.EpgRepository
import top.yogiczy.mytv.core.data.repositories.iptv.IptvRepository
import top.yogiczy.mytv.core.data.utils.ChannelAlias
import top.yogiczy.mytv.core.data.utils.ChannelUtil
import top.yogiczy.mytv.core.data.utils.Constants
import top.yogiczy.mytv.core.data.utils.Logger
import top.yogiczy.mytv.tv.sync.CloudSync
import top.yogiczy.mytv.tv.sync.CloudSyncData
import top.yogiczy.mytv.tv.ui.material.Snackbar
import top.yogiczy.mytv.tv.ui.material.SnackbarType
import top.yogiczy.mytv.tv.ui.utils.Configs
import java.util.Calendar
import kotlin.time.measureTimedValue

class MainViewModel : ViewModel() {
    private val log = Logger.create("MainViewModel")

    private val _uiState = MutableStateFlow<MainUiState>(MainUiState.Loading())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var _lastJob: Job? = null

    var needRefresh: () -> Unit = {}

    init {
        viewModelScope.launch {
            pullCloudSyncData()
            init()
            _lastJob?.join()
            refreshOtherIptvSource()
        }
        startAutoRefreshLoop()
    }

    /**
     * 定时静默刷新直播源
     *
     * 电视常年不关机，只靠「启动时判断缓存是否过期」是不够的：
     * 一直开着不动的机器，列表永远不会更新。
     *
     * 间隔取「直播源缓存时间」，每分钟核对一次设置，改了能很快生效；
     * 设成「不缓存」或「永久」时不启用定时刷新。
     */
    private fun startAutoRefreshLoop() {
        viewModelScope.launch {
            var elapsed = 0L
            var epgElapsed = 0L

            while (true) {
                delay(60_000)
                elapsed += 60_000
                epgElapsed += 60_000

                // 节目单过期检查放在最前面：它不看直播源的刷新间隔，
                // 而下面几个 continue 会跳过后续语句，放后面会被吞掉
                if (epgElapsed >= EPG_CHECK_INTERVAL_MS) {
                    epgElapsed = 0
                    checkEpgStale()
                }

                val interval = Configs.iptvSourceCacheTime
                if (interval <= 0L || interval == Long.MAX_VALUE) {
                    elapsed = 0
                    continue
                }
                if (elapsed < interval) continue
                elapsed = 0

                if (!Configs.iptvSourceAutoRefresh) continue
                if (_uiState.value !is MainUiState.Ready) continue

                log.i("定时刷新直播源开始")
                runCatching {
                    IptvRepository(Configs.iptvSourceCurrent).refreshChannelGroupList()
                }.onSuccess { fresh ->
                    log.i("定时刷新直播源成功（${fresh.sumOf { it.channelList.size }}个频道）")
                    publishChannelGroupList(fresh, silent = true)
                    mergeEpgMetadata()
                }.onFailure {
                    log.w("定时刷新直播源失败，继续使用当前列表：${it.message}")
                }
            }
        }
    }

    /**
     * 后台检查节目单是否过期，过期就立即静默更新
     *
     * 只读本地缓存文件时间，不发网络请求；真正需要更新时才走 [refreshEpg]。
     * 这样电视常年不关机也能保持节目单新鲜，不必等用户重启 App。
     */
    private suspend fun checkEpgStale() {
        if (!Configs.epgEnable || !Configs.epgAutoRefresh) return
        if (_uiState.value !is MainUiState.Ready) return
        if (epgRefreshing) return

        val ageHours = runCatching {
            EpgRepository(resolveEpgSource()).cacheAgeHours()
        }.getOrDefault(0L)
        if (ageHours < Configs.epgStaleHours) return

        log.i("定时检查：节目单${ageText(ageHours)}，立即后台更新")
        refreshEpg(force = true, silent = true)
    }

    fun init(forceRefresh: Boolean = false) {
        _lastJob?.cancel()
        _uiState.value = MainUiState.Loading("加载直播源")
        _lastJob = viewModelScope.launch {
            if (forceRefresh) {
                runCatching { IptvRepository(Configs.iptvSourceCurrent).clearCache() }
                    .onFailure { log.w("清除直播源缓存失败: ${it.message}") }
            }
            ChannelAlias.refresh()
            refreshChannel()
            refreshEpg()
            mergeEpgMetadata()
        }
    }

    private suspend fun pullCloudSyncData() {
        if (!Configs.cloudSyncAutoPull) return

        _uiState.value = MainUiState.Loading("拉取云端数据")
        runCatching {
            val syncData = CloudSync.pull()

            if (syncData != CloudSyncData.EMPTY) {
                syncData.apply()
                needRefresh()
            }
        }
    }

    private suspend fun refreshChannel() {
        val repository = IptvRepository(Configs.iptvSourceCurrent)

        // 缓存优先：有缓存就先把界面点亮，缓存是否过期都不再阻塞首屏。
        // 过期后改由后台静默刷新，成功才替换列表，正在播放的频道不会被打断。
        // 「不缓存」设置下仍走下面的阻塞流程，尊重用户要每次拿最新的意图。
        val cached = repository.getCachedChannelGroupList()
        if (cached != null && cached.isNotEmpty() && Configs.iptvSourceCacheTime > 0L) {
            log.i("使用本地缓存进入（${cached.sumOf { it.channelList.size }}个频道）")
            publishChannelGroupList(cached)

            if (!isIptvCacheExpired(repository)) return

            log.i("直播源缓存已过期，改为后台静默刷新")
            val sourceName = Configs.iptvSourceCurrent.name
            viewModelScope.launch {
                runCatching { repository.refreshChannelGroupList() }
                    .onSuccess { fresh ->
                        // 刷新期间用户可能切了直播源或点了重载，旧源的结果直接丢掉
                        if (Configs.iptvSourceCurrent.name != sourceName) return@onSuccess

                        log.i("后台刷新直播源成功（${fresh.sumOf { it.channelList.size }}个频道）")
                        publishChannelGroupList(fresh, silent = true)
                        mergeEpgMetadata()
                    }
                    .onFailure {
                        log.w("后台刷新直播源失败，继续使用缓存：${it.message}")
                    }
            }
            return
        }

        // 没有任何缓存（首次安装或刚清过缓存）：只能等这一次网络
        _uiState.value = MainUiState.Loading("加载直播源")

        flow {
            emit(repository.getChannelGroupList(Configs.iptvSourceCacheTime))
        }
            .retryWhen { e, attempt ->
                if (attempt >= Constants.NETWORK_RETRY_COUNT) return@retryWhen false
                if (e !is HttpException) return@retryWhen false

                _uiState.value =
                    MainUiState.Loading("加载直播源(${attempt + 1}/${Constants.NETWORK_RETRY_COUNT})...")
                delay(Constants.NETWORK_RETRY_INTERVAL)
                true
            }
            .catch {
                _uiState.value = MainUiState.Error(it.message)
            }
            .collect { publishChannelGroupList(it) }
    }

    /** 缓存是否已过期：本地源视为永不过期 */
    private fun isIptvCacheExpired(repository: IptvRepository): Boolean {
        if (Configs.iptvSourceCurrent.isLocal) return false

        val cacheTime = Configs.iptvSourceCacheTime
        return when {
            cacheTime <= 0L -> true                 // 设为「不缓存」
            cacheTime == Long.MAX_VALUE -> false    // 设为「永久」
            else -> System.currentTimeMillis() - repository.lastModified() >= cacheTime
        }
    }

    /**
     * 把一份原始频道列表加工后发布到界面
     *
     * @param silent 后台刷新时为 true：不把界面切回加载态，避免看到遮罩闪一下
     */
    private suspend fun publishChannelGroupList(raw: ChannelGroupList, silent: Boolean = false) {
        val merged = mergeSimilarChannel(raw, silent)
        val hybrid = hybridChannel(merged, silent)

        _uiState.value = MainUiState.Ready(
            channelGroupList = hybrid,
            filteredChannelGroupList = withContext(Dispatchers.Default) {
                ChannelGroupList(hybrid.filter { it.name !in Configs.iptvChannelGroupHiddenList })
                    .withMetadata()
            },
        )

        refreshChannelFavoriteList(Configs.iptvSourceCurrent, hybrid)
    }

    private suspend fun mergeSimilarChannel(
        channelGroupList: ChannelGroupList,
        silent: Boolean = false,
    ): ChannelGroupList =
        withContext(Dispatchers.Default) {
            if (!Configs.iptvSimilarChannelMerge) return@withContext channelGroupList

            if (!silent) _uiState.value = MainUiState.Loading("合并相似频道")

            return@withContext ChannelGroupList(channelGroupList.map { group ->
                group.copy(
                    channelList = ChannelList(group.channelList
                        .groupBy { channel -> channel.standardName }
                        .map { (standardName, similarChannels) ->
                            if (similarChannels.size == 1) {
                                similarChannels.first()
                            } else {
                                val firstChannel = similarChannels.first()
                                val mergedLineList = similarChannels
                                    .asSequence()
                                    .flatMap { channel ->
                                        channel.lineList.asSequence().map { line ->
                                            line.copy(name = channel.name)
                                        }
                                    }
                                    .distinctBy { it.url }
                                    .toList()

                                firstChannel.copy(
                                    name = standardName,
                                    lineList = ChannelLineList(mergedLineList)
                                )
                            }
                        }
                    )
                )
            })
        }

    private suspend fun hybridChannel(
        channelGroupList: ChannelGroupList,
        silent: Boolean = false,
    ) =
        withContext(Dispatchers.Default) {
            if (!silent && Configs.iptvHybridMode != Configs.IptvHybridMode.DISABLE) {
                _uiState.value = MainUiState.Loading("混合直播源")
            }

            return@withContext when (Configs.iptvHybridMode) {
                Configs.IptvHybridMode.DISABLE -> channelGroupList
                Configs.IptvHybridMode.IPTV_FIRST -> {
                    ChannelGroupList(channelGroupList.map { group ->
                        group.copy(channelList = ChannelList(group.channelList.map { channel ->
                            channel.copy(
                                lineList = ChannelLineList(
                                    channel.lineList + ChannelUtil.getHybridWebViewLines(channel.epgName)
                                )
                            )
                        }))
                    })
                }

                Configs.IptvHybridMode.HYBRID_FIRST -> {
                    ChannelGroupList(channelGroupList.map { group ->
                        group.copy(channelList = ChannelList(group.channelList.map { channel ->
                            channel.copy(
                                lineList = ChannelLineList(
                                    ChannelUtil.getHybridWebViewLines(channel.epgName) + channel.lineList
                                )
                            )
                        }))
                    })
                }
            }
        }

    /** 节目单正在更新，避免后台定时检查和手动更新撞在一起 */
    @Volatile
    private var epgRefreshing = false

    private fun ageText(hours: Long): String = when {
        hours == Long.MAX_VALUE -> "本地还没有缓存"
        hours <= 0L -> "刚刚更新过"
        else -> "已 ${hours} 小时未更新"
    }

    /**
     * 获取节目单
     *
     * @param force 忽略「刷新时间阈值」与过期判断，直接清缓存重新下载
     * @param silent 后台静默模式：失败只记日志，不弹提示、也不清空界面上的节目单
     */
    private suspend fun refreshEpg(force: Boolean = false, silent: Boolean = false) {
        if (!Configs.epgEnable) return
        if (_uiState.value !is MainUiState.Ready) return
        if (epgRefreshing) {
            log.i("节目单正在更新，跳过本次请求")
            return
        }

        val staleHours = Configs.epgStaleHours
        val ageHours = EpgRepository(resolveEpgSource()).cacheAgeHours()
        val tooOld = ageHours >= staleHours

        // 过期判断优先于刷新时间阈值：节目单已经太久没更新就直接拉，
        // 不再等到设定钟点。电视常年不关机时，只靠阈值等下去，
        // 节目单会一直停在几天前，而且一天只更新一次。
        if (!force && !tooOld) {
            val threshold = Configs.epgRefreshTimeThreshold
            if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) < threshold) {
                log.i("当前未到 ${threshold}:00，且节目单${ageText(ageHours)}，暂不获取")
                return
            }
        }

        epgRefreshing = true
        try {
            if (force || tooOld) EpgList.clearCache()

            val ready = _uiState.value as? MainUiState.Ready ?: return
            val filteredChannels = withContext(Dispatchers.Default) {
                (ready.channelGroupList.channelList + Configs.iptvChannelFavoriteList.map { it.channel })
                    .map { it.epgName }
            }

            val epgSource = resolveEpgSource()
            val repository = EpgRepository(epgSource)

            var epgList: EpgList? = null
            var lastError: Exception? = null
            for (attempt in 0..Constants.NETWORK_RETRY_COUNT) {
                if (attempt > 0) delay(Constants.NETWORK_RETRY_INTERVAL)
                try {
                    epgList = repository.getEpgList()
                    break
                } catch (ex: Exception) {
                    lastError = ex
                    // 只有 HTTP 层面的失败值得重试，解析之类的错误重试也是白等
                    if (ex !is HttpException) break
                }
            }

            val fresh = epgList
            if (fresh == null) {
                // 失败时保留界面现有的节目单：清空会让用户直接看不到任何节目
                log.e("节目单获取失败，保留现有节目单", lastError)
                if (!silent) {
                    Snackbar.show("节目单获取失败，请检查网络连接", type = SnackbarType.ERROR)
                }
                return
            }

            val filtered = withContext(Dispatchers.Default) {
                EpgList(fresh.filter { epg -> epg.channelList.any { it in filteredChannels } })
            }

            (_uiState.value as? MainUiState.Ready)?.let { latest ->
                _uiState.value = latest.copy(epgList = filtered)
            }
            log.i("节目单更新完成（${epgSource.name}）：${filtered.size} 个频道")
        } finally {
            epgRefreshing = false
        }
    }

    /**
     * 解析本次应使用的节目单来源
     *
     * 跟随直播源时优先使用直播源中定义的节目单地址
     */
    private suspend fun resolveEpgSource(): EpgSource {
        if (Configs.epgSourceFollowIptv) {
            IptvRepository(Configs.iptvSourceCurrent).getEpgUrl()?.let { epgUrl ->
                return EpgSource(
                    name = Configs.iptvSourceCurrent.name,
                    url = epgUrl,
                )
            }
        }

        return Configs.epgSourceCurrent
    }

    /**
     * 手动更新节目单
     *
     * 和自动刷新的区别：
     * 1. 不看「刷新时间阈值」，什么时候点什么时候拉
     * 2. 先清掉本地 xml/json 缓存，保证走的是一定是网络而不是旧缓存
     * 3. 拉完直接刷新界面上的节目单，不用退出设置页
     *
     * @return 成功时返回给用户看的统计文本，失败时返回异常
     */
    suspend fun refreshEpgManually(): Result<String> {
        if (!Configs.epgEnable) {
            return Result.failure(IllegalStateException("节目单未启用，请先打开「节目单启用」"))
        }

        val uiState = _uiState.value as? MainUiState.Ready
            ?: return Result.failure(IllegalStateException("直播源还没加载完，请稍后再试"))

        return runCatching {
            val epgSource = resolveEpgSource()
            log.i("手动更新节目单（${epgSource.name}）开始")

            val repository = EpgRepository(epgSource)
            repository.clearCache()
            EpgList.clearCache()

            val timed = measureTimedValue {
                var epgList: EpgList? = null
                var lastException: Exception? = null

                for (attempt in 0..Constants.NETWORK_RETRY_COUNT) {
                    if (attempt > 0) delay(Constants.NETWORK_RETRY_INTERVAL)

                    try {
                        epgList = repository.getEpgList()
                        break
                    } catch (ex: Exception) {
                        lastException = ex
                        log.w("手动更新节目单第${attempt + 1}次失败：${ex.message}")
                    }
                }

                epgList ?: throw (lastException ?: Exception("获取节目单失败"))
            }

            val filteredChannels =
                (uiState.channelGroupList.channelList + Configs.iptvChannelFavoriteList.map { it.channel }).map { it.epgName }

            val epgList = withContext(Dispatchers.Default) {
                EpgList(timed.value.filter { epg -> epg.channelList.any { it in filteredChannels } })
            }

            (_uiState.value as? MainUiState.Ready)?.let {
                _uiState.value = it.copy(epgList = epgList)
            }

            val seconds = timed.duration.inWholeSeconds
            log.i("手动更新节目单完成：${epgList.size}个频道，${epgList.sumOf { it.programmeList.size }}个节目，耗时${seconds}秒")

            "节目单已更新：${epgList.size}个频道 / ${epgList.sumOf { it.programmeList.size }}个节目，耗时${seconds}秒"
        }
    }

    private suspend fun mergeEpgMetadata() = withContext(Dispatchers.Default) {
        if (_uiState.value is MainUiState.Ready) {
            val channelGroupList = (_uiState.value as MainUiState.Ready).channelGroupList
            val epgList = (_uiState.value as MainUiState.Ready).epgList

            if (epgList.all { epg -> epg.logo == null }) return@withContext

            _uiState.value = (_uiState.value as MainUiState.Ready).copy(
                channelGroupList = ChannelGroupList(channelGroupList.map { group ->
                    group.copy(channelList = ChannelList(group.channelList.map { channel ->
                        channel.copy(
                            logo = epgList.match(channel)?.logo ?: channel.logo
                        )
                    }))
                }),
                epgList = epgList,
            )
        }
    }

    private suspend fun refreshOtherIptvSource() {
        val needRefreshNames = Configs.iptvChannelFavoriteList.map { it.iptvSourceName }.distinct()
            .filter { it != Configs.iptvSourceCurrent.name }

        (Constants.IPTV_SOURCE_LIST + Configs.iptvSourceList)
            .filter { it.name in needRefreshNames }
            .forEach { iptvSource ->
                runCatching {
                    val channelGroupList =
                        IptvRepository(iptvSource).getChannelGroupList(Configs.iptvSourceCacheTime)

                    refreshChannelFavoriteList(iptvSource, channelGroupList)
                }
            }
    }

    private suspend fun refreshChannelFavoriteList(
        iptvSource: IptvSource,
        channelGroupList: ChannelGroupList,
    ) = withContext(Dispatchers.Default) {
        Configs.iptvChannelFavoriteList =
            ChannelFavoriteList(Configs.iptvChannelFavoriteList.map { channelFavorite ->
                if (iptvSource.name != channelFavorite.iptvSourceName) return@map channelFavorite

                val newChannel = channelGroupList
                    .firstOrNull { group -> group.name == channelFavorite.groupName }?.channelList
                    ?.firstOrNull { channel -> channel.name == channelFavorite.channel.name }

                channelFavorite.copy(channel = newChannel ?: channelFavorite.channel)
            })
        needRefresh()
    }

    companion object {
        var instance: MainViewModel? = null

        /** 节目单过期检查间隔（毫秒） */
        private val EPG_CHECK_INTERVAL_MS = Constants.EPG_AUTO_REFRESH_CHECK_MINUTES * 60_000L
    }
}

sealed interface MainUiState {
    data class Loading(val message: String? = null) : MainUiState
    data class Error(val message: String? = null) : MainUiState
    data class Ready(
        val channelGroupList: ChannelGroupList = ChannelGroupList(),
        val filteredChannelGroupList: ChannelGroupList = ChannelGroupList(),
        val epgList: EpgList = EpgList(),
    ) : MainUiState
}

val mainVM: MainViewModel
    @Composable get() = MainViewModel.instance ?: viewModel<MainViewModel>().also {
        MainViewModel.instance = it
    }