package top.yogiczy.mytv.tv.ui.screen.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import top.yogiczy.mytv.core.data.entities.git.GitRelease
import top.yogiczy.mytv.core.data.network.probeSpeeds
import top.yogiczy.mytv.core.data.repositories.git.GitRepository
import top.yogiczy.mytv.core.data.utils.Constants
import top.yogiczy.mytv.core.data.utils.Globals
import top.yogiczy.mytv.core.data.utils.Logger
import top.yogiczy.mytv.core.util.utils.Downloader
import top.yogiczy.mytv.core.util.utils.compareVersion
import top.yogiczy.mytv.tv.ui.material.Snackbar
import top.yogiczy.mytv.tv.ui.material.SnackbarType
import java.io.File

class UpdateViewModel(
    debugLatestRelease: GitRelease? = null,
) : ViewModel() {
    private val log = Logger.create("UpdateViewModel")

    /** 后台预下载用的作用域：跟 ViewModel 同生命周期，页面退出不受影响 */
    private val prepareScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prepareJob: Job? = null

    private var _isChecking by mutableStateOf(false)
    val isChecking get() = _isChecking

    /** 检查失败的原因，空表示没有失败 */
    private var _checkError by mutableStateOf("")
    val checkError get() = _checkError

    private var _isUpdating by mutableStateOf(false)
    val isUpdating get() = _isUpdating

    private var _isUpdateAvailable by mutableStateOf(false)
    val isUpdateAvailable get() = _isUpdateAvailable

    private var _updateDownloaded by mutableStateOf(false)
    val updateDownloaded get() = _updateDownloaded

    private var _latestRelease by mutableStateOf(debugLatestRelease ?: GitRelease())
    val latestRelease get() = _latestRelease

    /** 安装包是否已经在后台准备好了（点「更新」可以直接安装） */
    private var _isPrepared by mutableStateOf(false)
    val isPrepared get() = _isPrepared

    /** 后台预下载进行中 */
    private var _isPreparing by mutableStateOf(false)
    val isPreparing get() = _isPreparing

    private val apkFile get() = File(Globals.cacheDir, "latest.apk")

    /** 记录预下载完成的版本号，避免旧包被当成新包 */
    private val apkMark get() = File(Globals.cacheDir, "latest.apk.ver")

    /**
     * 检查更新
     *
     * 清单本身也走并发竞速：国内能直连的清单通道只有两三个，
     * 顺序重试会卡在「连上但不给数据」的代理上十几秒。
     *
     * @param force 强制重新检查。切换更新通道、手动点「检查更新」时必须为 true，
     *              否则一旦上次检测到新版本，就会直接返回、永远不再请求。
     */
    suspend fun checkUpdate(currentVersion: String, channel: String, force: Boolean = false) {
        if (_isChecking) return
        if (_isUpdateAvailable && !force) return

        try {
            log.i("开始检查更新（${channel}）...")

            _isChecking = true
            _checkError = ""
            if (force) _isUpdateAvailable = false

            val releaseUrl = Constants.GIT_RELEASE_LATEST_URL[channel] ?: return
            val candidates = Constants.buildManifestUrls(releaseUrl)

            _latestRelease = GitRepository().latestReleaseRaced(candidates)
            _isUpdateAvailable = _latestRelease.version.compareVersion(currentVersion) > 0

            log.i(
                "当前版本: $currentVersion，最新版本: ${_latestRelease.version}，" +
                        "是否可更新: $_isUpdateAvailable，" +
                        "包大小: ${_latestRelease.size}，镜像数: ${_latestRelease.mirrors.size}"
            )

            _isPrepared = isPreparedPackage()
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            log.e("检查更新失败", ex)
            _checkError = "检查更新失败，请检查网络或更新地址"
            _isUpdateAvailable = false
            _latestRelease = _latestRelease.copy(description = ex.message ?: "检查更新失败")
        } finally {
            _isChecking = false
        }
    }

    /**
     * 后台预下载安装包
     *
     * 「点更新很慢」本质是 17MB 要在国内网络下拖几十秒到几分钟。
     * 发现新版本就先悄悄下好，用户点「更新」时直接进安装器，感知上是秒装。
     */
    fun prepareInBackground(enabled: Boolean) {
        if (!enabled) return
        if (!_isUpdateAvailable || _updateDownloaded) return
        if (isPreparedPackage()) {
            _isPrepared = true
            return
        }
        if (prepareJob?.isActive == true) return

        val release = _latestRelease
        prepareJob = prepareScope.launch {
            _isPreparing = true
            try {
                log.i("开始后台预下载 ${release.version}")
                val urls = rankBySpeed(
                    Constants.buildApkUrls(release.downloadUrl, release.mirrors)
                )
                Downloader.downloadToAny(
                    urls = urls,
                    filePath = apkFile.path,
                    expectedSize = release.size,
                    expectedSha256 = release.sha256,
                )

                if (_latestRelease.version == release.version) {
                    apkMark.writeText(release.version)
                    _isPrepared = true
                    log.i("安装包预下载完成，点更新即可直接安装")
                }
            } catch (ex: CancellationException) {
                log.w("预下载已取消")
            } catch (ex: Exception) {
                log.e("预下载失败", ex)
            } finally {
                _isPreparing = false
            }
        }
    }

    suspend fun downloadAndUpdate(latestFile: File) {
        if (!_isUpdateAvailable) return
        if (_isUpdating) return

        try {
            prepareJob?.cancel()
            prepareJob = null

            _isUpdating = true
            _updateDownloaded = false

            // 后台已经下好了，这里只做一次大小校验，不再走网络
            if (isPreparedPackage()) {
                log.i("安装包已就绪，直接安装")
                Snackbar.show("安装包已就绪，开始安装")
                _updateDownloaded = true
                return
            }

            log.i("开始下载更新...")
            Snackbar.show(
                "开始下载更新",
                leadingLoading = true,
                duration = 10_000,
                id = "downloadProcess",
            )

            val release = _latestRelease
            val urls = rankBySpeed(Constants.buildApkUrls(release.downloadUrl, release.mirrors))

            Downloader.downloadToAny(
                urls = urls,
                filePath = latestFile.path,
                expectedSize = release.size,
                expectedSha256 = release.sha256,
            ) {
                Snackbar.show(
                    "正在下载更新: $it%",
                    leadingLoading = true,
                    duration = 10_000,
                    id = "downloadProcess"
                )
            }

            apkMark.writeText(release.version)
            _updateDownloaded = true
            Snackbar.show("下载更新成功")
            log.i("下载更新成功")
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            Snackbar.show("下载更新失败", type = SnackbarType.ERROR)
            log.e("下载更新失败", ex)
        } finally {
            _isUpdating = false
        }
    }

    /**
     * 按实测吞吐给候选地址排序
     *
     * 只读前 512KB 判断值不值得下完整包：gh-proxy 这类通道能建连、能回 200，
     * 然后一个字节都不发，不先试一脚就会白等一次完整超时。
     */
    private suspend fun rankBySpeed(urls: List<String>): List<String> {
        if (urls.size <= 1) return urls

        val speeds = probeSpeeds(urls)
        log.i(
            "通道测速: " + speeds.joinToString(", ") {
                "${it.first.take(56)}=${if (it.second > 0) "${it.second / 1024}KB/s" else "不可用"}"
            }
        )

        // 全部探测失败时保持原顺序（可能是探测被限流，但完整下载能过）
        return if (speeds.all { it.second <= 0 }) urls else speeds.map { it.first }
    }

    /** 已下载的安装包是否就是当前这个版本 */
    private fun isPreparedPackage(): Boolean {
        if (!_isUpdateAvailable) return false

        val file = apkFile
        if (!file.exists() || file.length() == 0L) return false

        val release = _latestRelease
        if (release.size > 0 && file.length() != release.size) return false

        val mark = runCatching { apkMark.takeIf { it.exists() }?.readText()?.trim() }.getOrNull()
        return mark == release.version
    }

    override fun onCleared() {
        prepareScope.coroutineContext.cancelChildren()
        super.onCleared()
    }

    companion object {
        var instance: UpdateViewModel? = null
    }
}

val updateVM: UpdateViewModel
    @Composable get() = UpdateViewModel.instance ?: viewModel<UpdateViewModel>().also {
        UpdateViewModel.instance = it
    }
