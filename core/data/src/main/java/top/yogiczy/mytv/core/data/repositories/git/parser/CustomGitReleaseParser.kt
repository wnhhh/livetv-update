package top.yogiczy.mytv.core.data.repositories.git.parser

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.yogiczy.mytv.core.data.entities.git.GitRelease
import top.yogiczy.mytv.core.data.utils.Globals

/**
 * 自定义发行版解析
 *
 * 清单文件由发布脚本生成（tv-stable/beta/dev.json），结构固定，所以按文件名识别。
 * 不再按 raw.githubusercontent.com 识别：清单主通道已经换成自建镜像和 jsDelivr，
 * 那两个域名都不含 github.com，老判断会让清单落到「不支持当前链接」。
 */
class CustomGitReleaseParser : GitReleaseParser {
    override fun isSupport(url: String): Boolean {
        return url.contains("tv-stable.json") ||
                url.contains("tv-beta.json") ||
                url.contains("tv-dev.json")
    }

    override suspend fun parse(data: String): GitRelease {
        val json = Globals.json.parseToJsonElement(data).jsonObject
        val asset = json["assets"]?.jsonArray?.firstOrNull()?.jsonObject

        return GitRelease(
            version = json.getValue("tag_name").jsonPrimitive.content.trimStart('v', 'V'),
            // 保留原始地址：下载时由 Constants.buildApkUrls 生成多通道候选
            downloadUrl = asset?.get("browser_download_url")?.jsonPrimitive?.content ?: "",
            description = json["body"]?.jsonPrimitive?.content ?: "",
            size = asset?.get("size")?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
            sha256 = asset?.get("sha256")?.jsonPrimitive?.content ?: "",
            mirrors = json["download_mirrors"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.content.takeIf { u -> u.isNotBlank() } }
                ?: emptyList(),
        )
    }
}