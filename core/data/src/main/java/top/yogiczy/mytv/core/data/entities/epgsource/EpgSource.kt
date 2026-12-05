package top.yogiczy.mytv.core.data.entities.epgsource

import kotlinx.serialization.Serializable
import top.yogiczy.mytv.core.data.utils.Globals
import java.io.File

/**
 * 节目单来源
 */
@Serializable
data class EpgSource(
    /**
     * 名称
     */
    val name: String = "",

    /**
     * 链接
     */
    val url: String = "",

    /**
     * 附加链接，与 url 合并使用（用于补齐主源缺失的频道，如港澳台）
     */
    val extraUrls: List<String> = emptyList(),

    /**
     * 附加链接是否只是同一份内容的镜像（备用通道）
     *
     * false（默认）：url 与 extraUrls 全部拉取并合并，用于补齐主源缺失的频道。
     * true：按顺序尝试，第一个成功的通道即视为全部内容，后面的不再下载。
     * 镜像模式下多个地址内容相同，全拉会白跑两三倍流量、首屏也多等几十秒。
     */
    val mirrors: Boolean = false,
) {

    fun cacheFileName(ext: String, index: Int = 0, sourceUrl: String = url) =
        "${cacheDir.name}/epg_source_${hashCode().toUInt().toString(16)}" +
            "${if (index == 0) "" else "_$index"}_${sourceUrl.hashCode().toUInt().toString(16)}.$ext"

    companion object {
        val cacheDir by lazy { File(Globals.cacheDir, "epg_source_cache") }

        val EXAMPLE = EpgSource(
            name = "测试节目单1",
            url = "http://1.2.3.4/all.xml",
        )
    }
}