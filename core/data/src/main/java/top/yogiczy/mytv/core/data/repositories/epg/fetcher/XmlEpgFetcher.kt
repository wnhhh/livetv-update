package top.yogiczy.mytv.core.data.repositories.epg.fetcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import java.io.BufferedInputStream
import java.util.zip.GZIPInputStream

/**
 * 节目单xml数据获取
 *
 * 部分源（如 epg.cdn.loc.cc/xml）地址不以 .gz 结尾，实际返回的却是 gzip 内容，
 * 因此不能只按后缀判断，需读取文件头魔数（1f 8b）再决定是否解压。
 */
class XmlEpgFetcher : EpgFetcher {
    override fun isSupport(url: String): Boolean {
        return !url.endsWith(".gz", ignoreCase = true)
    }

    override suspend fun fetch(body: ResponseBody) = withContext(Dispatchers.IO) {
        val stream = BufferedInputStream(body.byteStream(), 64 * 1024)

        stream.mark(2)
        val first = stream.read()
        val second = stream.read()
        stream.reset()

        if (first == 0x1f && second == 0x8b) GZIPInputStream(stream, 64 * 1024) else stream
    }
}
