package top.yogiczy.mytv.core.data.utils

import top.yogiczy.mytv.core.data.entities.epgsource.EpgSource
import top.yogiczy.mytv.core.data.entities.epgsource.EpgSourceList
import top.yogiczy.mytv.core.data.entities.iptvsource.IptvSource
import top.yogiczy.mytv.core.data.entities.iptvsource.IptvSourceList

/**
 * 常量
 */
object Constants {
    /**
     * 应用 标题
     */
    const val APP_TITLE = "电视直播"

    /**
     * 应用 代码仓库
     */
    const val APP_REPO = "https://github.com/wnhhh/livetv-update"

    /**
     * 应用 说明
     */
    const val APP_DESC = "个人自用的电视直播应用"

    /**
     * 直播源（发布在 GitHub，三条通道同一份文件）
     *
     * 仓库 wnhhh/iptv-list，由 8.138.155.100:8899 的 IPTV 服务生成并推送，
     * 自建那个地址就是源头，内容与代理拿到的一致（实测 MD5 相同）。
     *
     * 2026-12-05 21:00 实测同 234KB 文件：
     *   gh-proxy      13.2s   ← 主通道，实时最新
     *   gcore         1.8s    但有 12 小时 CDN 缓存，可能拿到旧表（实测差 185 行）
     *   自建 8899     0.7s    最快，且与 gh-proxy 内容完全一致
     *
     * 顺序说明：主通道放 gh-proxy 是为了「一定拿到最新」，自建虽然快但单机无 CDN，
     * 只在前面都失败时兜底，避免所有人都压在这台 2GB 的云服务器上。
     */
    const val IPTV_PROXY_URL =
        "https://gh-proxy.com/raw.githubusercontent.com/wnhhh/iptv-list/main/iptv.txt"

    const val IPTV_CDN_URL =
        "https://gcore.jsdelivr.net/gh/wnhhh/iptv-list@main/iptv.txt"

    const val IPTV_SELF_URL = "http://8.138.155.100:8899/iptv.txt"

    /**
     * 已迁移的旧服务器直播源地址
     *
     * 2026-12-19 服务从 111.228.23.40 迁到 8.138.155.100。
     * 老用户的配置里存的是旧 IP，迁移时按这个集合识别「内置直播源」再换成新地址。
     */
    val LEGACY_IPTV_URLS = setOf(
        "http://111.228.23.40:8899/iptv.txt",
    )

    /**
     * 直播源
     */
    val IPTV_SOURCE_LIST = IptvSourceList(
        listOf(
            IptvSource(
                name = "我的直播源",
                // 顺序按 2026-12-12 实测重排（230KB 文件）：
                //   自建 8899 0.67s ← 实时，iptv.txt 每 30 分钟更新
                //   gcore    1.7s  ← 有 12h CDN 缓存，发版后可能滞后
                //   gh-proxy 5.0s  ← 最后兜底
                // 主通道必须放自建：直播源半小时一变，CDN 缓存会让大家拿到旧列表。
                // 自建单机 + 3Mbps 出口，只在启动和 6 小时刷新时拉，并发不高；
                // 真被打爆就自动落到 gcore，不至于整屏空白。
                url = IPTV_SELF_URL,
                extraUrls = listOf(IPTV_CDN_URL, IPTV_PROXY_URL),
            ),
        )
    )

    /**
     * 直播源缓存时间（毫秒）
     *
     * 缓存有效期内启动直接读取本地文件，不再下载和解析；
     * 需要立即拉取最新直播源时，使用「刷新订阅源」按钮强制刷新。
     */
    const val IPTV_SOURCE_CACHE_TIME = 1000 * 60 * 60 * 6L // 6小时

    /**
     * 聚合节目单（GitHub 自动发布）
     *
     * 8.138.155.100 上的聚合器把 loc.cc + epg.pw(CN/HK/TW) + 市级台合并成一份标准 XMLTV，
     * 每天 04:20 / 10:20 / 16:20 / 22:20 生成，04:35 / 10:35 / 16:35 / 22:35 推到
     * GitHub 仓库 wnhhh/epg（单 commit，force push，不堆历史）。
     *
     * 默认走 jsDelivr 的 gcore 节点（即 GitHub 加速 CDN），注意它对分支引用
     * 有约 12 小时缓存；App 本身每天只刷新一次节目单，影响不大。
     * 备用依次是 gh-proxy 加速代理、jsDelivr 的 testingcf 节点、自建直连，
     * 四者内容完全一致（MD5 相同），只在上一通道报错时才会往下试
     * （EpgSource.mirrors = true，见 Constants.EPG_SOURCE_LIST）。
     *
     * 2026-12-05 19:00 外网实测同 1.8MB 文件，各节点差异极大：
     *   gcore.jsdelivr    3.7 ~ 4.0s   ← 默认
     *   testingcf.jsdelivr 3.4 ~ 4.6s
     *   gh-proxy.com      16 ~ 75s（波动大，文件越大越慢）
     *   fastly.jsdelivr   23 ~ 27s（小文件测试曾最快，大文件被限速）
     * 结论：别用 258KB 的小文件挑 CDN，限速策略在大文件上完全不同。
     *
     * raw.githubusercontent.com 在国内多数网络不可达，不要直接填。
     */
    const val EPG_AGGREGATED_URL =
        "https://gcore.jsdelivr.net/gh/wnhhh/epg@main/epg.xml.gz"

    /** 备用 1：gh-proxy 加速代理 */
    const val EPG_AGGREGATED_URL_BACKUP =
        "https://gh-proxy.com/raw.githubusercontent.com/wnhhh/epg/main/epg.xml.gz"
    // 已从聚合源的通道列表移除：1.8MB 走 gh-proxy 实测只有 23~59KB/s，
    // 45 秒直接超时，留着只会让主通道失败后先空等一轮。保留常量仅作兼容引用。

    /** 备用 2：jsDelivr testingcf 节点（与 gcore 不同骨干，gcore 抽风时可用） */
    const val EPG_AGGREGATED_URL_BACKUP2 =
        "https://testingcf.jsdelivr.net/gh/wnhhh/epg@main/epg.xml.gz"

    /**
     * 历届内置默认地址（含被替换掉的通道）
     *
     * 用户在设置里选中的源是整对象序列化存进 SP 的，改常量不会影响已经存下的快照。
     * 升级时按 URL 命中这里把老配置换成本次内置源，用户自建的源不受影响。
     */
    val LEGACY_EPG_AGGREGATED_URLS = setOf(
        // 3.3.29 ~ 3.3.31：fastly 节点（小文件测速误导，1.8MB 时被限速到 69KB/s）
        "https://fastly.jsdelivr.net/gh/wnhhh/epg@main/epg.xml.gz",
        // 2026-12-19 服务迁移前的自建地址
        "http://111.228.23.40:18086/epg.xml.gz",
    )

    /**
     * 聚合节目单（自建直连，同一份内容）
     *
     * 云服务器直接吐文件，没有 CDN 缓存，实测 1.8MB / 5s。CDN 抽风时切到这个。
     */
    const val EPG_AGGREGATED_URL_SELF = "http://8.138.155.100:18086/epg.xml.gz"

    /**
     * 市级台补充节目单（自建服务）
     *
     * 公开 EPG 源不收录的市级台，由 8.138.155.100 上的抓取服务每天 04:10 从电视猫生成，
     * 输出标准 XMLTV，字段与其它源一致。已包含在聚合节目单里，这里保留单源方便排查。
     */
    const val CITY_EPG_URL = "http://8.138.155.100:18086/city.xml"

    /**
     * 节目单来源
     *
     * 原默认 live.fanmingming.com/e.xml 已不可用（连接超时），改为下列实测可用的源。
     * 列表第一项为默认来源，用户可在「设置 → 节目单 → 节目单来源」里切换或自行添加。
     *
     * 2026-12-05 起默认走自建聚合服务：公开源（loc.cc + epg.pw）与市级台在服务器端
     * 合并成一份 XMLTV，客户端只请求一个地址，不用再自己拉 5 个源、解压 60MB。
     * 成品同时发布到 GitHub（wnhhh/epg），每天 4 次；见 EPG_AGGREGATED_URL。
     *
     * 2026-12-05 实测（聚合源对一个 2900 条直播源的匹配结果）
     *   卫视 40/40、香港 12/12、台湾 19/20、央视 44/49、数字付费 10/10、体育 15/18、少儿 12/16
     *   剩下的缺口是县级台（公开渠道无排期）和境外频道，与源本身无关。
     *
     * 说明：再叠加第三方聚合源（peterhchina、老白菜、laobaiepg 港澳台专线）实测没有任何增量，
     * 公开数据源已到天花板。县级台（上虞、嵊州、龙游、句容等）需要运营商内网 EPG。
     *
     * 注意：节目单抓取器按文件头（gzip 魔数）与 URL 后缀共同判断压缩格式，
     * 因此 epg.cdn.loc.cc/xml 这种「地址不带 .gz、内容其实是 gzip」的源也能正确解压。
     */
    val EPG_SOURCE_LIST = EpgSourceList(
        listOf(
            EpgSource(
                name = "聚合节目单（推荐·自建直连）",
                // 主通道必须是自己这台：EPG 每 6 小时更新一次，
                // 而 jsDelivr 的 s-maxage 是 12 小时，实测新产物推上去后
                // gcore / testingcf 两个节点仍在发旧文件（1.83MB vs 新的 1.24MB）。
                // 拿 12 小时前的节目单比多等 1 秒严重得多。
                url = EPG_AGGREGATED_URL_SELF,
                // 三个通道是同一份文件的镜像，按台名去重后不会出现重复节目。
                // mirrors = true 表示「失败才往下试」：命中第一个通道就停。
                // 2026-12-12 实测：自建 434KB/s(3.0s) → gcore 610KB/s → testingcf 458KB/s
                extraUrls = listOf(
                    EPG_AGGREGATED_URL,
                    EPG_AGGREGATED_URL_BACKUP2,
                ),
                mirrors = true,
            ),
            EpgSource(
                name = "聚合节目单（自建直连·实时）",
                url = EPG_AGGREGATED_URL_SELF,
            ),
            EpgSource(
                name = "直连合并（备用·不依赖自建服务）",
                url = "https://epg.cdn.loc.cc/xml",
                extraUrls = listOf(
                    "https://epg.pw/xmltv/epg_CN.xml.gz",
                    "https://epg.pw/xmltv/epg_HK.xml.gz",
                    "https://epg.pw/xmltv/epg_TW.xml.gz",
                    // 市级台补充源：自建服务，每天 04:10 从电视猫抓取（公开源不收录这些频道）
                    CITY_EPG_URL,
                ),
            ),
            EpgSource(
                name = "市级台补充（自建·仅市级）",
                url = CITY_EPG_URL,
            ),
            EpgSource(
                name = "epg.pw 大陆（轻量）",
                url = "https://epg.pw/xmltv/epg_CN.xml.gz",
            ),
            EpgSource(
                name = "老白菜 大陆（卫视最全）",
                url = "https://laobaiepg.laobaitv.net/guide.xml.gz",
            ),
            EpgSource(
                name = "老张 51zmt（最轻·央卫）",
                url = "https://gitee.com/taksssss/tv/raw/main/epg/51zmt.xml.gz",
            ),
            EpgSource(
                name = "ERW（七天回看·体育少儿较全）",
                url = "https://gitee.com/taksssss/tv/raw/main/epg/erw.xml.gz",
            ),
        )
    )

    /**
     * 节目单刷新时间阈值（小时）
     */
    const val EPG_REFRESH_TIME_THRESHOLD = 2 // 不到2点不刷新

    /**
     * 节目单「太旧」判定（小时）
     *
     * 本地缓存超过这个时长就不再受上面的刷新时间阈值限制，立刻在后台更新。
     * 电视常年不关机，只在启动时判断一次的话，节目单会一直停在几天前。
     *
     * 取 6 小时是为了对齐服务端：聚合节目单每天 04:35 / 10:35 / 16:35 / 22:35 更新四次，
     * 设成 12 小时的话用户最多会看到半天前的排期，当天晚上新增的节目看不到。
     */
    const val EPG_STALE_HOURS = 6

    /**
     * 后台检查节目单是否过期的间隔（分钟）
     *
     * 只比对缓存文件的修改时间，不发网络请求，开销可以忽略。
     */
    const val EPG_AUTO_REFRESH_CHECK_MINUTES = 10

    /**
     * 频道图标提供
     *
     * {name} 频道名称
     *
     * {name|lowercase} 转成小写
     *
     * {name|uppercase} 转成大写
     *
     * 支持用英文逗号分隔多个模板，按顺序回退：前一个加载失败自动换下一个。
     * 原默认的 live.fanmingming.com 已停服（连接失败），改为经 GitHub 加速代理取
     * fanmingming/live 仓库里的台标（实测央视、卫视、港澳台中文台名命中率约 60%~80%，
     * 单张平均 3 秒）。第三个是直连地址，留着给能直连 GitHub 的网络用。
     */
    const val CHANNEL_LOGO_PROVIDER =
        "https://gh-proxy.com/raw.githubusercontent.com/fanmingming/live/main/tv/{name|uppercase}.png," +
                "https://ghfast.top/raw.githubusercontent.com/fanmingming/live/main/tv/{name|uppercase}.png," +
                "https://live.fanmingming.com/tv/{name|uppercase}.png"

    /**
     * 把 [CHANNEL_LOGO_PROVIDER] 模板展开成一组候选地址
     *
     * 模板之间用英文逗号分隔，空项会被丢弃。
     */
    fun buildChannelLogoUrls(provider: String, channelName: String): List<String> {
        return provider.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { tpl ->
                tpl.replace("{name}", channelName)
                    .replace("{name|lowercase}", channelName.lowercase())
                    .replace("{name|uppercase}", channelName.uppercase())
            }
    }

    /**
     * GitHub 加速代理列表
     *
     * 只在完全拿不到别的通道时兜底。2026-12-05 实测这两家在国内家宽上：
     * gh-proxy.com 连接能建立但 12s 零字节，ghfast.top 直接连不上 ——
     * 它们是「顺序重试」方案里最坑的一环，挂住时只能等满超时，
     * 所以更新流程已改为并发竞速（见 [buildManifestUrls] / raceText），
     * 不再靠这里的顺序。
     */
    val GITHUB_PROXIES = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/",
    )

    /**
     * 主代理地址（保留给需要单地址的场景）
     */
    const val GITHUB_PROXY = "https://gh-proxy.com/"

    /**
     * 更新清单 / 安装包的通道
     *
     * 2026-12-05 22:00 在国内家宽（本机标称带宽实测 15MB/s）拉 17.7MB 安装包，
     * 各通道差了两个数量级。这就是「点更新很慢」的全部原因：老流程按顺序重试，
     * 头一个 gh-proxy 挂住不报错，只能干等超时，最后落到直连 33KB/s。
     *
     *   自建 18086（京东云）      375KB/s  ≈ 47s   ← 主通道，实时、可控
     *   testingcf.jsdelivr       470KB/s  ≈ 38s   ← 备 1，分支引用有 12 小时缓存
     *   gcore.jsdelivr           375KB/s  ≈ 47s
     *   gh-proxy.com             连上后 12s 零字节
     *   ghfast.top / ghproxy.net / gh.llkk.cc / hub.gitmirror.com / ghps.cc  连不上
     *   github.com 直连           33~51KB/s ≈ 6 分钟
     *
     * 多线程没有收益：jsDelivr 单流 375KB/s，4 线程合计 330KB/s，
     * 瓶颈是对端总带宽而不是单连接，所以不做分段下载。
     * 直连 GitHub 倒是 8 线程能到 270KB/s（单流 33KB/s），但也就是备胎水平。
     *
     * 因此：清单和安装包都并发打全部通道，谁先回用谁（raceText），
     * 再由 Downloader 测速挑最快的完整下载。
     */
    const val UPDATE_MIRROR_BASE = "http://8.138.155.100:18086/update"

    /**
     * 更新清单所在目录（仓库 main 分支根）
     *
     * 必须指向自己的仓库：原先指向上游作者，点「检查更新」会读到别人的版本、
     * 下载到别人的安装包（签名不同还会安装失败）。
     */
    private const val UPDATE_REPO_RAW =
        "https://raw.githubusercontent.com/wnhhh/livetv-update/main"

    /**
     * 各更新渠道对应的清单文件
     *
     * 存的是不带代理的原始地址，请求时由 [buildManifestUrls] 派生候选并发竞速。
     */
    val GIT_RELEASE_LATEST_URL = mapOf(
        "stable" to "${UPDATE_REPO_RAW}/tv-stable.json",
        "beta" to "${UPDATE_REPO_RAW}/tv-beta.json",
        "dev" to "${UPDATE_REPO_RAW}/tv-dev.json",
    )

    /**
     * 给原始地址生成一组候选 URL：依次套用各代理，最后附加直连地址兜底
     */
    fun buildProxyUrls(url: String): List<String> {
        if (url.isBlank()) return emptyList()
        if (GITHUB_PROXIES.any { url.startsWith(it) }) return listOf(url)

        return GITHUB_PROXIES.map { it + url } + url
    }

    /**
     * 清单候选地址：自建镜像 → jsDelivr → gh-proxy → 直连
     *
     * 主通道放自建（发布脚本会同步一份到 18086/update/），因为它实时：
     * jsDelivr 对分支引用有 12 小时缓存，刚发的版本可能查不到。
     */
    fun buildManifestUrls(rawUrl: String): List<String> {
        val file = rawUrl.substringAfterLast('/')
        if (file.isBlank()) return emptyList()

        return listOf(
            "$UPDATE_MIRROR_BASE/$file",
            "https://testingcf.jsdelivr.net/gh/wnhhh/livetv-update@main/$file",
            "$GITHUB_PROXY$rawUrl",
            rawUrl,
        )
    }

    /**
     * 安装包候选地址
     *
     * @param mirrors 清单里的 download_mirrors（发布脚本写入的自建镜像），优先使用
     */
    fun buildApkUrls(downloadUrl: String, mirrors: List<String>): List<String> {
        val urls = mutableListOf<String>()
        urls += mirrors
        if (downloadUrl.isNotBlank()) urls += buildProxyUrls(downloadUrl)
        return urls.filter { it.isNotBlank() }.distinct()
    }

    /**
     * 网络请求重试次数
     *
     * 直播源拉取失败时会先重试，失败后回退本地缓存；
     * 重试次数过多会让启动长时间卡在加载界面，故限制为 3 次。
     */
    const val NETWORK_RETRY_COUNT = 3L

    /**
     * 网络请求重试间隔时间（毫秒）
     */
    const val NETWORK_RETRY_INTERVAL = 3000L

    /**
     * 播放器 userAgent
     */
    const val VIDEO_PLAYER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 10; Android TV) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    /**
     * 播放器加载超时
     */
    const val VIDEO_PLAYER_LOAD_TIMEOUT = 1000L * 15 // 15秒

    /**
     * 日志历史最大保留条数
     */
    const val LOG_HISTORY_MAX_SIZE = 100

    /**
     * 界面 临时频道界面显示时间
     */
    const val UI_TEMP_CHANNEL_SCREEN_SHOW_DURATION = 2000L // 2秒

    /**
     * 界面 超时未操作自动关闭界面
     */
    const val UI_SCREEN_AUTO_CLOSE_DELAY = 1000L * 15 // 15秒

    /**
     * 界面 时间显示前后范围
     */
    const val UI_TIME_SCREEN_SHOW_DURATION = 1000L * 30 // 前后30秒
}