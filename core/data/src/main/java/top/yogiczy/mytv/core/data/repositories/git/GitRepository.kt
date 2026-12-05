package top.yogiczy.mytv.core.data.repositories.git

import top.yogiczy.mytv.core.data.entities.git.GitRelease
import top.yogiczy.mytv.core.data.network.raceText
import top.yogiczy.mytv.core.data.network.request
import top.yogiczy.mytv.core.data.repositories.git.parser.GitReleaseParser
import top.yogiczy.mytv.core.data.utils.Loggable

/**
 * git数据获取
 */
class GitRepository : Loggable("GitRepository") {

    /**
     * 获取最新发行版
     */
    suspend fun latestRelease(url: String): GitRelease {
        log.d("获取最新发行版: $url")

        try {
            val parser = GitReleaseParser.instances.first { it.isSupport(url) }
            return url.request { body -> parser.parse(body.string()) }!!
        } catch (ex: Exception) {
            log.e("获取最新发行版失败", ex)
            throw Exception("获取最新发行版失败，请检查网络连接", ex)
        }
    }

    /**
     * 并发请求多个地址获取最新发行版
     *
     * 更新清单必须实时，而国内能直连的清单通道只有两三个，
     * 且其中 gh-proxy 经常「连上但不给数据」——顺序重试会卡在它身上十几秒。
     * 这里改成同时发请求，第一个成功返回的胜出（raceText），
     * 其余立刻取消；解析仍按第一个（主通道）地址选解析器。
     */
    suspend fun latestReleaseRaced(urls: List<String>, timeoutMs: Long = 6000L): GitRelease {
        if (urls.isEmpty()) throw Exception("没有可用的更新地址")

        val text = raceText(urls, timeoutMs)
        val parser = GitReleaseParser.instances.first { it.isSupport(urls.first()) }
        return parser.parse(text)
    }

    /**
     * 依次尝试多个地址获取最新发行版
     *
     * 保留给不支持并发竞速的场景；更新流程已改用 [latestReleaseRaced]。
     */
    suspend fun latestReleaseWithFallback(urls: List<String>): GitRelease {
        if (urls.isEmpty()) throw Exception("没有可用的更新地址")

        var lastError: Exception? = null

        urls.forEachIndexed { index, url ->
            try {
                return latestRelease(url)
            } catch (ex: Exception) {
                log.w("第 ${index + 1} 个地址获取清单失败，换下一个")
                lastError = ex
            }
        }

        throw lastError ?: Exception("获取最新发行版失败")
    }
}