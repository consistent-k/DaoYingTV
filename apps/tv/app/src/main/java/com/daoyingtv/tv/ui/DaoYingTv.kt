package com.daoyingtv.tv.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.android.awaitFrame
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import androidx.tv.material3.lightColorScheme
import com.daoyingtv.tv.R
import com.daoyingtv.tv.Screen
import com.daoyingtv.tv.TvModel
import com.daoyingtv.tv.playback.TvPlayback
import kotlinx.coroutines.delay

private const val EXIT_CONFIRM_MS = 2_000L

@Composable
fun DaoYingTv(model: TvModel, exit: () -> Unit) {
    WebTheme(model.dark) {
        val p = web
        val colors = if (model.dark) darkColorScheme(primary = p.action, background = p.workspace, surface = p.panel, onSurface = p.text)
        else lightColorScheme(primary = p.action, background = p.workspace, surface = p.panel, onSurface = p.text)
        MaterialTheme(colorScheme = colors) {
            val screen = model.screen
            var exitDeadline by remember(screen) { mutableLongStateOf(0L) }
            LaunchedEffect(exitDeadline) {
                if (exitDeadline != 0L) {
                    delay((exitDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    exitDeadline = 0L
                }
            }
            BackHandler {
                if (model.back()) {
                    exitDeadline = 0L
                } else {
                    val now = SystemClock.elapsedRealtime()
                    if (now < exitDeadline) exit()
                    else exitDeadline = now + EXIT_CONFIRM_MS
                }
            }
            val playback = model.playback
            val pages = rememberSaveableStateHolder()
            if (screen == Screen.Playback && playback != null) {
                TvPlayback(playback, model, onReturn = { model.back() }, onProgress = model::storeProgress)
            } else {
                Box(Modifier.fillMaxSize()) {
                    Shell(model, pages)
                    if (exitDeadline != 0L) {
                        Text(
                            stringResource(R.string.exit_confirm),
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp)
                                .background(p.elevated, RoundedCornerShape(10.dp))
                                .border(1.dp, p.border, RoundedCornerShape(10.dp))
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            color = p.text,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }
}

private data class NavigationItem(val title: String, val icon: Glyph, val screen: Screen)

@Composable
private fun Shell(model: TvModel, pages: SaveableStateHolder) {
    val p = web
    val selected = when (model.navigationScreen) {
        Screen.Home, Screen.Cms, Screen.Discover, Screen.Detail -> Screen.Home
        else -> model.navigationScreen
    }
    val content = remember(model.screen) { FocusRequester() }
    val contentZone = remember(model.screen) { FocusRequester() }
    val items = listOf(
        NavigationItem("发现", Glyph.Compass, Screen.Home),
        NavigationItem("搜索中心", Glyph.Search, Screen.Search),
        NavigationItem("收藏夹", Glyph.Star, Screen.Favorites),
        NavigationItem("观看记录", Glyph.History, Screen.History),
        NavigationItem("设置", Glyph.Settings, Screen.Setup)
    )
    val navRequesters = remember { items.associate { it.screen to FocusRequester() } }
    val nav = navRequesters.getValue(selected)
    val headerSearch = remember { FocusRequester() }
    val headerBrowse = remember { FocusRequester() }
    val header = if (model.screen == Screen.Search) headerBrowse else headerSearch
    LaunchedEffect(model.screen, model.focusKey) {
        val key = model.focusKey ?: return@LaunchedEffect
        val target = when {
            key == "header:search" -> headerSearch
            key == "header:browse" -> headerBrowse
            key == "entry" -> content
            key.startsWith("nav:") -> navRequesters.entries.firstOrNull { it.key.name == key.removePrefix("nav:") }?.value
            else -> null
        } ?: return@LaunchedEffect
        repeat(2) {
            awaitFrame()
            if (runCatching { target.requestFocus() }.getOrDefault(false)) {
                model.rememberFocus(key)
                return@LaunchedEffect
            }
        }
        if (key == "entry" && runCatching { contentZone.requestFocus() }.getOrDefault(false)) model.rememberFocus(key)
    }
    CompositionLocalProvider(NavTarget provides nav, HeaderTarget provides header) {
        Column(Modifier.fillMaxSize().background(p.workspace)) {
            Row(
                Modifier.fillMaxWidth().height(54.dp).background(p.panel).padding(horizontal = 18.dp)
                    .directionalZone(down = contentZone, block = setOf(FocusDirection.Up, FocusDirection.Left, FocusDirection.Right)),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(p.action), contentAlignment = Alignment.Center) {
                    WebIcon(Glyph.Logo, p.actionText, 19.dp)
                }
                Text(stringResource(R.string.app_name), color = p.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                val fromCms = model.screen == Screen.Cms
                WebAction(if (fromCms) "返回发现" else "按视频源浏览", {
                    if (fromCms) model.home() else model.navigate(Screen.Cms, "header:browse")
                }, Modifier.focusRequester(headerBrowse).focusProperties {
                    up = FocusRequester.Cancel
                    down = contentZone
                    left = FocusRequester.Cancel
                    right = if (model.screen == Screen.Search) FocusRequester.Cancel else headerSearch
                }, look = ButtonLook.Plain, icon = if (fromCms) Glyph.Compass else Glyph.Grid, minHeight = 34.dp)
                if (model.screen == Screen.Search) Text("搜索中心", color = p.secondary, fontSize = 14.sp)
                else WebAction("搜索电影、剧集", { model.navigate(Screen.Search, "header:search") }, Modifier.focusRequester(headerSearch).focusProperties {
                    up = FocusRequester.Cancel
                    down = contentZone
                    left = headerBrowse
                    right = FocusRequester.Cancel
                }, icon = Glyph.Search, minHeight = 34.dp)
            }
            Spacer(Modifier.fillMaxWidth().height(1.dp).background(p.border))
            Row(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier.width(126.dp).fillMaxHeight().clip(shape).background(p.panel).border(1.dp, p.border, shape).padding(7.dp)
                        .directionalZone(up = header, right = contentZone, block = setOf(FocusDirection.Left, FocusDirection.Down)),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items.forEachIndexed { index, item ->
                        val active = selected == item.screen
                        WebAction(
                            item.title,
                            {
                                if (item.screen == Screen.Home) model.home()
                                else model.navigate(item.screen, if (model.screen == Screen.Home) "nav:" + item.screen.name else null)
                            },
                            // Sidebar traversal is a straight column; Right enters the visible content group.
                            Modifier.fillMaxWidth().focusRequester(navRequesters.getValue(item.screen)).focusProperties {
                                up = items.getOrNull(index - 1)?.let { navRequesters.getValue(it.screen) } ?: header
                                down = items.getOrNull(index + 1)?.let { navRequesters.getValue(it.screen) } ?: FocusRequester.Cancel
                                left = FocusRequester.Cancel
                                right = contentZone
                            },
                            look = if (active) ButtonLook.Selected else ButtonLook.Plain,
                            icon = item.icon, minHeight = 42.dp,
                            padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 9.dp, vertical = 6.dp)
                        )
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().clip(shape).background(p.panel).border(1.dp, p.border, shape)
                    .focusRequester(contentZone)
                    .directionalZone(up = header, left = nav, block = setOf(FocusDirection.Down, FocusDirection.Right))) {
                    if (model.screen == Screen.Detail) DetailPage(model, content)
                    else pages.SaveableStateProvider(model.screen.name) {
                        when (model.screen) {
                            Screen.Home -> DiscoveryHome(model, content)
                            Screen.Cms, Screen.Discover, Screen.Search -> CatalogPage(model, content)
                            Screen.Favorites, Screen.History -> LibraryPage(model, content)
                            Screen.Setup -> SettingsPage(model, content)
                            else -> Unit
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(23.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.app_footer, java.util.Calendar.getInstance().get(java.util.Calendar.YEAR), stringResource(R.string.app_name)),
                    color = p.secondary, fontSize = 10.sp)
            }
        }
    }
}
