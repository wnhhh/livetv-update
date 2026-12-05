package top.yogiczy.mytv.core.util.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 安装包下载
 *
 * 与旧实现的区别：
 * 1. 先写 .tmp、校验通过再改名 —— 半截包被系统安装器读到会直接报「解析失败」，
 *    而用户看到的是「下载完了却装不上」；
 * 2. 边下边写盘，不再 body.bytes() 一次性读进内存；
 * 3. 有 connect/read 超时 —— 旧版没有，通道挂住时能一直等下去；
 * 4. 清单给了 size / sha256 就校验，防止代理返回错误页面或残缺包；
 * 5. 已存在同样大小且校验通过的文件直接跳过（配合后台预下载）。
 */
object Downloader {
    private const val BUFFER_SIZE = 64 * 1024
    private const val CONNECT_TIMEOUT_MS = 8000L
    private const val READ_TIMEOUT_MS = 20_000L
    private const val CALL_TIMEOUT_MS = 15 * 60 * 1000L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()
    }

    /**
     * 依次尝试多个下载地址，成功后返回
     *
     * @param urls 已按速度排好序的候选地址（调用方先测速）
     * @param expectedSize 期望字节数，0 表示不校验
     * @param expectedSha256 期望 SHA-256，空表示不校验
     */
    suspend fun downloadToAny(
        urls: List<String>,
        filePath: String,
        expectedSize: Long = 0L,
        expectedSha256: String = "",
        onProgressCb: ((Int) -> Unit)? = null,
    ) = withContext(Dispatchers.IO) {
        val candidates = urls.filter { it.isNotBlank() }.distinct()
        if (candidates.isEmpty()) throw Exception("没有可用的下载地址")

        val target = File(filePath)

        // 清单带了大小时才敢跳过：没有大小就没有任何依据判断旧文件是不是同一个包
        if (expectedSize > 0 && isValid(target, expectedSize, expectedSha256)) {
            onProgressCb?.invoke(100)
            return@withContext
        }

        val temp = File("$filePath.tmp")
        var lastError: Exception? = null

        for ((index, url) in candidates.withIndex()) {
            try {
                temp.delete()
                fetch(url, temp, expectedSize, onProgressCb)

                if (!isValid(temp, expectedSize, expectedSha256)) {
                    throw Exception("校验失败：大小或 SHA-256 不符")
                }

                target.delete()
                if (!temp.renameTo(target)) throw Exception("改名临时文件失败")

                onProgressCb?.invoke(100)
                return@withContext
            } catch (ex: CancellationException) {
                temp.delete()
                throw ex
            } catch (ex: Exception) {
                lastError = Exception("${ex.message} ($url)", ex)
                temp.delete()
                println("下载失败（第 ${index + 1}/${candidates.size} 个地址）：${ex.message}")
            }
        }

        throw lastError ?: Exception("下载文件失败")
    }

    private fun fetch(
        url: String,
        dest: File,
        expectedSize: Long,
        onProgressCb: ((Int) -> Unit)?,
    ) {
        val request = Request.Builder()
            .url(url)
            // 代理节点可能缓存旧包，这里明确要求回源
            .header("Cache-Control", "no-cache, no-store, max-age=0")
            .header("Pragma", "no-cache")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception("HTTP ${response.code}")

            val body = response.body ?: throw Exception("响应为空")
            val total = if (expectedSize > 0) expectedSize else body.contentLength()

            var downloaded = 0L
            var lastPercent = -1

            FileOutputStream(dest).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        downloaded += read

                        if (total > 0) {
                            val percent = (downloaded * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgressCb?.invoke(percent)
                            }
                        }
                    }
                }
            }

            if (total > 0 && downloaded != total) {
                throw Exception("下载不完整：$downloaded/$total")
            }
        }
    }

    private fun isValid(file: File, expectedSize: Long, expectedSha256: String): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        if (expectedSize > 0 && file.length() != expectedSize) return false
        if (expectedSha256.isBlank()) return true

        return sha256Of(file).equals(expectedSha256.trim(), ignoreCase = true)
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
