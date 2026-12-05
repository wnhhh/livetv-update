package top.yogiczy.mytv.core.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 竞速用的客户端
 *
 * 与 OkHttpExtensions 里的全局客户端分开：竞速需要按请求设置 callTimeout，
 * 而且超时的连接会被直接 cancel，不应该污染共享连接池的复用统计。
 */
private val raceClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(true)
        .build()
}

/**
 * 并发请求多个地址，返回第一个成功且内容非空的响应
 *
 * 目的只有一个：不要被「连上了但不给数据」的代理拖住。
 * 顺序重试时 gh-proxy 这类通道能建连、能返回 200，然后 12s 一个字节都不发，
 * 用户看到的就是转圈 —— 这里谁先回谁上，剩下的立刻取消。
 *
 * @param timeoutMs 单个地址的硬超时，从发起到读完 body
 * @throws Exception 全部地址都失败时抛出最后一个错误
 */
suspend fun raceText(urls: List<String>, timeoutMs: Long = 6000L): String = coroutineScope {
    val candidates = urls.filter { it.isNotBlank() }.distinct()
    if (candidates.isEmpty()) throw Exception("没有可用的地址")

    val channel = Channel<Result<String>>(Channel.UNLIMITED)

    val jobs = candidates.map { url ->
        launch(Dispatchers.IO) {
            channel.send(runCatching { fetchText(url, timeoutMs) })
        }
    }

    try {
        var lastError: Throwable? = null
        repeat(candidates.size) {
            val result = channel.receive()
            result.getOrNull()?.let { return@coroutineScope it }
            lastError = result.exceptionOrNull()
        }
        throw lastError ?: Exception("获取失败")
    } finally {
        jobs.forEach { it.cancel() }
        channel.close()
    }
}

private suspend fun fetchText(url: String, timeoutMs: Long): String {
    val client = raceClient.newBuilder()
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    val request = Request.Builder()
        .url(url)
        .header("Cache-Control", "no-cache, no-store, max-age=0")
        .header("Pragma", "no-cache")
        .build()

    val response = withTimeoutOrNull(timeoutMs) { client.newCall(request).await() }
        ?: throw Exception("请求超时: $url")

    response.use {
        if (!it.isSuccessful) throw Exception("${it.code}: ${it.message} ($url)")
        val body = it.body?.string()
        if (body.isNullOrBlank()) throw Exception("响应为空: $url")
        return body
    }
}

/**
 * 并发探测多个地址的下载吞吐，返回按速度降序排列的地址
 *
 * 只读取前 [bytes] 字节就断开，用来判断这条通道值不值得下完整包。
 * 不支持 Range 的服务器会直接返回 200 + 全量包，这里读到额度就主动关连接，
 * 不会把 17MB 白拉一遍。
 *
 * @return Pair(地址, 字节/秒)，失败的地址速度为 0，排在最后
 */
suspend fun probeSpeeds(
    urls: List<String>,
    bytes: Int = 512 * 1024,
    timeoutMs: Long = 7000L,
): List<Pair<String, Long>> = coroutineScope {
    urls.filter { it.isNotBlank() }.distinct()
        .map { url -> async(Dispatchers.IO) { url to probeSpeed(url, bytes, timeoutMs) } }
        .awaitAll()
        .sortedByDescending { it.second }
}

private fun probeSpeed(url: String, bytes: Int, timeoutMs: Long): Long {
    val client = raceClient.newBuilder()
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    val request = Request.Builder()
        .url(url)
        .header("Range", "bytes=0-${bytes - 1}")
        .header("Cache-Control", "no-cache")
        .build()

    val start = System.currentTimeMillis()
    return try {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return 0L
            val source = response.body?.source() ?: return 0L

            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (total < bytes) {
                val want = minOf(buffer.size.toLong(), bytes - total).toInt()
                val read = source.read(buffer, 0, want)
                if (read <= 0) break
                total += read
                if (System.currentTimeMillis() - start > timeoutMs) break
            }

            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1)
            // 太少的数据不足以判断速度（多半是 TLS 后立刻断了），当作不可用
            if (total < 64 * 1024) 0L else total * 1000 / elapsed
        }
    } catch (ex: Exception) {
        0L
    }
}
