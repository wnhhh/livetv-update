package top.yogiczy.mytv.tv.ui.screen.settings.subcategories

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import top.yogiczy.mytv.tv.ui.rememberChildPadding
import top.yogiczy.mytv.tv.ui.screen.components.AppScreen
import top.yogiczy.mytv.tv.ui.theme.MyTvTheme
import top.yogiczy.mytv.tv.ui.utils.handleKeyEvents

/**
 * 节目单过期判定
 *
 * 本地节目单超过设定的时长就当「太旧」，不再等刷新时间阈值，直接后台更新。
 */
@Composable
fun SettingsEpgStaleHoursScreen(
    modifier: Modifier = Modifier,
    staleHoursProvider: () -> Int = { 12 },
    onStaleHoursChanged: (Int) -> Unit = {},
    onBackPressed: () -> Unit = {},
) {
    val currentStaleHours = staleHoursProvider()
    // 小时档位：一整天内按常规粒度，再补两天和三天的长档
    val staleHoursList = (1..24).toList() + listOf(48, 72)

    val childPadding = rememberChildPadding()

    AppScreen(
        modifier = modifier.padding(top = 10.dp),
        header = { Text("设置 / 节目单 / 过期判定") },
        canBack = true,
        onBackPressed = onBackPressed,
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(6),
            contentPadding = childPadding.copy(top = 10.dp).paddingValues,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(staleHoursList) { hours ->
                ListItem(
                    modifier = Modifier
                        .handleKeyEvents(onSelect = { onStaleHoursChanged(hours) }),
                    headlineContent = {
                        Text(
                            text = "${hours} 小时",
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    },
                    trailingContent = {
                        if (currentStaleHours == hours) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                            )
                        }
                    },
                    colors = ListItemDefaults.colors(
                        containerColor = MaterialTheme.colorScheme.onSurface.copy(0.1f),
                    ),
                    selected = false,
                    onClick = {},
                )
            }
        }
    }
}

@Preview(device = "id:Android TV (720p)")
@Composable
private fun SettingsEpgStaleHoursScreenPreview() {
    MyTvTheme {
        SettingsEpgStaleHoursScreen()
    }
}
