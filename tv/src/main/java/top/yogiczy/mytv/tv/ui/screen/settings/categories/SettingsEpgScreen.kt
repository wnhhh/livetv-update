package top.yogiczy.mytv.tv.ui.screen.settings.categories

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.tooling.preview.Preview
import androidx.tv.material3.Switch
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import top.yogiczy.mytv.core.data.entities.epgsource.EpgSource
import top.yogiczy.mytv.tv.ui.material.Snackbar
import top.yogiczy.mytv.tv.ui.material.SnackbarType
import top.yogiczy.mytv.tv.ui.screen.settings.SettingsViewModel
import top.yogiczy.mytv.tv.ui.screen.settings.components.SettingsCategoryScreen
import top.yogiczy.mytv.tv.ui.screen.settings.components.SettingsListItem
import top.yogiczy.mytv.tv.ui.screen.settings.settingsVM
import top.yogiczy.mytv.tv.ui.theme.MyTvTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsEpgScreen(
    modifier: Modifier = Modifier,
    settingsViewModel: SettingsViewModel = settingsVM,
    toEpgSourceScreen: () -> Unit = {},
    toEpgRefreshTimeThresholdScreen: () -> Unit = {},
    toEpgStaleHoursScreen: () -> Unit = {},
    onRefreshEpg: suspend () -> Result<String> = {
        Result.failure(IllegalStateException("当前环境不支持手动更新节目单"))
    },
    onBackPressed: () -> Unit = {},
) {
    // 状态提到列表外面，滚动时不会丢
    var epgUpdating by remember { mutableStateOf(false) }
    var epgUpdateResult by remember { mutableStateOf<String?>(null) }
    var epgLastUpdatedAt by remember { mutableStateOf(epgCacheLastModified()) }
    val coroutineScope = rememberCoroutineScope()

    SettingsCategoryScreen(
        modifier = modifier,
        header = { Text("设置 / 节目单") },
        onBackPressed = onBackPressed,
    ) { firstItemFocusRequester ->
        item {
            SettingsListItem(
                modifier = Modifier.focusRequester(firstItemFocusRequester),
                headlineContent = "节目单启用",
                supportingContent = "首次加载时可能会较为缓慢",
                trailingContent = { Switch(settingsViewModel.epgEnable, null) },
                onSelect = { settingsViewModel.epgEnable = !settingsViewModel.epgEnable },
            )
        }

        item {
            SettingsListItem(
                headlineContent = "跟随直播源",
                supportingContent = "优先使用直播源中定义的节目单",
                trailingContent = { Switch(settingsViewModel.epgSourceFollowIptv, null) },
                onSelect = {
                    settingsViewModel.epgSourceFollowIptv = !settingsViewModel.epgSourceFollowIptv
                },
            )
        }

        item {
            val currentEpgSource = settingsViewModel.epgSourceCurrent

            SettingsListItem(
                headlineContent = "自定义节目单",
                trailingContent = { Text(currentEpgSource.name) },
                onSelect = toEpgSourceScreen,
                link = true,
            )
        }

        item {
            val epgRefreshTimeThreshold = settingsViewModel.epgRefreshTimeThreshold

            SettingsListItem(
                headlineContent = "刷新时间阈值",
                trailingContent = { Text("${epgRefreshTimeThreshold}:00") },
                supportingContent = "时间不到${epgRefreshTimeThreshold}:00节目单将不会自动刷新，手动更新不受此限制",
                onSelect = toEpgRefreshTimeThresholdScreen,
                link = true,
            )
        }

        item {
            val autoRefresh = settingsViewModel.epgAutoRefresh

            SettingsListItem(
                headlineContent = "自动后台更新",
                supportingContent = if (autoRefresh) {
                    "节目单超过「过期判定」时长会立刻在后台更新，不必等到刷新时间阈值"
                } else {
                    "只按刷新时间阈值更新，电视长期不重启时会一直用旧节目单"
                },
                trailingContent = { Switch(autoRefresh, null) },
                onSelect = {
                    settingsViewModel.epgAutoRefresh = !autoRefresh
                },
            )
        }

        item {
            val staleHours = settingsViewModel.epgStaleHours

            SettingsListItem(
                headlineContent = "过期判定",
                supportingContent = "超过 $staleHours 小时未更新即视为过期，立刻后台更新（「自动后台更新」关闭时不生效）",
                trailingContent = { Text("$staleHours 小时") },
                onSelect = toEpgStaleHoursScreen,
                link = true,
            )
        }

        item {
            SettingsListItem(
                headlineContent = "立即更新节目单",
                supportingContent = when {
                    epgUpdating -> "正在重新下载，源较大时可能需要十几秒…"
                    epgUpdateResult != null -> epgUpdateResult
                    epgLastUpdatedAt > 0 -> "上次更新：${formatTime(epgLastUpdatedAt)}"
                    else -> "本地还没有节目单缓存，建议现在更新一次"
                },
                trailingContent = { Text(if (epgUpdating) "更新中…" else "更新") },
                onSelect = {
                    if (!epgUpdating) {
                        epgUpdating = true
                        epgUpdateResult = null

                        coroutineScope.launch {
                            val result = onRefreshEpg()
                            epgUpdating = false
                            epgLastUpdatedAt = epgCacheLastModified()

                            result
                                .onSuccess {
                                    epgUpdateResult = it
                                    Snackbar.show(it)
                                }
                                .onFailure {
                                    val message =
                                        "节目单更新失败：${it.message ?: it::class.simpleName ?: "未知错误"}"
                                    epgUpdateResult = message
                                    Snackbar.show(message, type = SnackbarType.ERROR)
                                }
                        }
                    }
                },
            )
        }
    }
}

/**
 * 本地节目单缓存（合并后的 json）最后修改时间，0 表示还没有缓存
 */
private fun epgCacheLastModified(): Long {
    return runCatching {
        EpgSource.cacheDir
            .listFiles()
            ?.filter { it.name.endsWith(".json") }
            ?.maxOfOrNull { it.lastModified() }
            ?: 0L
    }.getOrDefault(0L)
}

private fun formatTime(timestamp: Long): String {
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
}

@Preview(device = "id:Android TV (720p)")
@Composable
private fun SettingsEpgScreenPreview() {
    MyTvTheme {
        SettingsEpgScreen()
    }
}
