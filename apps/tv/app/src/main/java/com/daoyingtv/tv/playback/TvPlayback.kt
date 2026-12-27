package com.daoyingtv.tv.playback

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import com.daoyingtv.tv.PlaybackLineOption
import com.daoyingtv.tv.PlaybackSession
import com.daoyingtv.tv.Selection
import com.daoyingtv.tv.TvModel
import com.daoyingtv.tv.data.TvPlaybackRates
import com.daoyingtv.tv.data.TvNetwork
import com.daoyingtv.tv.probe
import com.daoyingtv.tv.ui.ButtonLook
import com.daoyingtv.tv.ui.Glyph
import com.daoyingtv.tv.ui.TvDialog
import com.daoyingtv.tv.ui.TvDialogActions
import com.daoyingtv.tv.ui.WebAction
import com.daoyingtv.tv.ui.web
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.delay
import java.util.Locale

private const val SeekStepMs = 10_000L
private const val SeekRepeatIntervalMs = 200L

internal fun seekHoldMultiplier(heldMs: Long): Int = when {
    heldMs >= 2_500L -> 4
    heldMs >= 1_200L -> 2
    else -> 1
}

private data class TimelineScrub(
    val key: Key,
    val target: Long,
    val updatedAt: Long,
    val holdMultiplier: Int? = null
)

@OptIn(UnstableApi::class)
@Composable
internal fun TvPlayback(
    session: PlaybackSession,
    model: TvModel,
    onReturn: () -> Unit,
    onProgress: (PlaybackSession, Long, Long, Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val recordProgress by rememberUpdatedState(onProgress)
    val media = remember(session.url) {
        MediaItem.Builder().setUri(session.url.toString()).apply {
            if (session.url.encodedPath.endsWith(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
    }
    val player = remember(session) {
        ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(OkHttpDataSource.Factory(TvNetwork.playbackClient(context.resources))))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    var playing by remember(player) { mutableStateOf(false) }
    var state by remember(player) { mutableStateOf(Player.STATE_IDLE) }
    var canSeek by remember(player) { mutableStateOf(false) }
    var position by remember(player) { mutableLongStateOf(session.positionMs) }
    var bufferedPosition by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var error by remember(player) { mutableStateOf<PlaybackFailure?>(null) }
    // Do not replace a good history record merely because a different line failed to start.
    var playbackStarted by remember(player) { mutableStateOf(false) }
    val lineOptions = remember(model.details, model.selection) { model.playbackLineOptions() }
    val hasAlternatives = lineOptions.any { !it.selected }
    val canSwitchLine = error?.preferLine == true && hasAlternatives
    var overlay by remember(player) { mutableStateOf(true) }
    var showRate by remember(player) { mutableStateOf(false) }
    var showLines by remember(player) { mutableStateOf(false) }
    var controlActivity by remember(player) { mutableLongStateOf(0L) }
    var wakeKey by remember(player) { mutableStateOf<Key?>(null) }
    val focusRequesters = remember { PlaybackControl.entries.associateWith { FocusRequester() } }
    var timelineFocused by remember(player) { mutableStateOf(false) }
    val timelineEnabled = canSeek && duration > 0L && error == null
    val previousEnabled = model.canStepEpisode(-1) && !model.busy
    val nextEnabled = model.canStepEpisode(1) && !model.busy
    val seekButtonsEnabled = canSeek && error == null
    val focusRows = PlaybackFocusRows(
        upper = buildList {
            if (previousEnabled) add(PlaybackControl.Previous)
            if (nextEnabled) add(PlaybackControl.Next)
            add(PlaybackControl.Rate)
            if (hasAlternatives && !model.busy) add(PlaybackControl.Lines)
            if (canSwitchLine && !model.busy) add(PlaybackControl.Retry)
        },
        lower = buildList {
            if (seekButtonsEnabled) add(PlaybackControl.Rewind)
            if (!model.busy) add(PlaybackControl.Play)
            if (seekButtonsEnabled) add(PlaybackControl.Forward)
            add(PlaybackControl.Return)
        },
        timelineEnabled = timelineEnabled
    )
    val hiddenFocus = remember { FocusRequester() }
    var lastFocused by remember(player) { mutableStateOf(PlaybackControl.Play) }
    var lastUpper by remember(player) { mutableStateOf(PlaybackControl.Rate) }
    var lastLower by remember(player) { mutableStateOf(PlaybackControl.Play) }
    var linesOrigin by remember(player) { mutableStateOf(PlaybackControl.Lines) }
    var restoringFocus by remember(player) { mutableStateOf<PlaybackControl?>(null) }

    fun controlFocus(control: PlaybackControl): Modifier {
        fun destination(target: PlaybackControl?): FocusRequester =
            target?.let(focusRequesters::getValue) ?: FocusRequester.Cancel
        return Modifier.focusRequester(focusRequesters.getValue(control))
            .onFocusChanged {
                if (it.isFocused) {
                    lastFocused = control
                    if (control in focusRows.upper) lastUpper = control
                    if (control in focusRows.lower) lastLower = control
                }
            }
            .focusProperties {
                val links = focusRows.links(control, lastUpper, lastLower)
                left = destination(links.left)
                right = destination(links.right)
                up = destination(links.up)
                down = destination(links.down)
            }
    }

    fun showControls() {
        controlActivity += 1
        overlay = true
    }

    fun closeRates() {
        restoringFocus = PlaybackControl.Rate
        showRate = false
    }

    fun openLines(origin: PlaybackControl) {
        if (!hasAlternatives || model.busy) return
        showControls()
        linesOrigin = origin
        showLines = true
    }

    fun closeLines() {
        restoringFocus = linesOrigin
        showLines = false
        showControls()
    }

    fun save() {
        if (!playbackStarted) return
        recordProgress(
            session,
            player.currentPosition,
            player.duration.takeUnless { it == C.TIME_UNSET } ?: 0L,
            player.playbackState == Player.STATE_ENDED
        )
    }

    fun seekTo(target: Long) {
        if (error != null || !player.isCurrentMediaItemSeekable) return
        val end = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val next = target.coerceIn(0, end)
        if (next != player.currentPosition) player.seekTo(next)
        position = next
        showControls()
    }

    fun seek(delta: Long) = seekTo(player.currentPosition + delta)

    fun retry() {
        showControls()
        if (error?.resetLivePosition == true) player.seekToDefaultPosition()
        error = null
        player.prepare()
        player.play()
    }

    fun toggle() {
        if (model.busy) return
        showControls()
        if (error != null && canSwitchLine) {
            openLines(PlaybackControl.Play)
        } else if (error != null) {
            retry()
        } else if (player.isPlaying) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                val tracks = player.currentTracks
                if (isPlaying && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO) && tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) {
                    playbackStarted = true
                }
                if (!isPlaying) {
                    overlay = true
                    save()
                }
                probe("player playing=" + isPlaying)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                state = playbackState
                canSeek = player.isCurrentMediaItemSeekable
                duration = player.duration.takeIf { it > 0 } ?: 0L
                if (playbackState == Player.STATE_ENDED) save()
                probe("player state=" + playbackState + " durationMs=" + duration)
            }

            override fun onRenderedFirstFrame() {
                playbackStarted = true
                probe("player first frame " + player.videoSize.width + "x" + player.videoSize.height)
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    probe("player seek from=" + oldPosition.positionMs + " to=" + newPosition.positionMs)
                }
            }

            override fun onPlayerError(exception: PlaybackException) {
                error = classifyPlaybackFailure(exception.errorCode)
                overlay = true
                probe("player error=" + exception.errorCodeName)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                save()
                player.pause()
            }
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        player.setMediaItem(media, session.positionMs)
        player.prepare()
        player.play()
        probe("player preparing " + (if (media.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8) "hls" else "auto"))
        onDispose {
            save()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
            probe("player released")
        }
    }

    LaunchedEffect(player) {
        var ticksSinceSave = 0
        while (true) {
            position = player.currentPosition
            bufferedPosition = player.bufferedPosition
            duration = player.duration.takeIf { it > 0 } ?: 0L
            canSeek = player.isCurrentMediaItemSeekable
            if (player.isPlaying && ++ticksSinceSave >= 10) {
                save()
                ticksSinceSave = 0
            }
            delay(1000)
        }
    }

    LaunchedEffect(player, model.rate) {
        player.setPlaybackSpeed(model.rate)
    }
    LaunchedEffect(player, state) {
        if (state == Player.STATE_ENDED && model.autoNext && model.canStepEpisode(1)) model.stepEpisode(1)
    }
    LaunchedEffect(player, playing, overlay, showRate, showLines, timelineFocused, controlActivity) {
        if (playing && overlay && !showRate && !showLines && !timelineFocused) {
            delay(3600)
            overlay = false
        }
    }

    // If playback failed, hiding the error overlay would leave a blank player.
    BackHandler(enabled = overlay && !showRate && !showLines && error == null) { overlay = false }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent {
            if (it.key == wakeKey) {
                if (it.type == KeyEventType.KeyUp) wakeKey = null
                return@onPreviewKeyEvent true
            }
            if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (it.key) {
                Key.MediaPlayPause -> { toggle(); true }
                Key.MediaPlay -> { if (!player.isPlaying) toggle(); true }
                Key.MediaPause -> { showControls(); player.pause(); true }
                Key.MediaFastForward -> { seek(SeekStepMs); true }
                Key.MediaRewind -> { seek(-SeekStepMs); true }
                Key.DirectionCenter, Key.Enter, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight -> {
                    val wasHidden = !overlay
                    // Consume the entire wake press so its key-up cannot activate the newly focused button.
                    if (wasHidden) wakeKey = it.key
                    showControls()
                    wasHidden
                }
                else -> false
            }
        }.then(
            if (overlay) Modifier
            else Modifier.focusRequester(hiddenFocus).focusable().pointerInput(player) {
                detectTapGestures(onTap = { showControls() })
            }
        )
    ) {
        AndroidView(
            factory = { PlayerView(it).apply {
                useController = false
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                this.player = player
            } },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize()
        )
        // The overlay mirrors the Web player: title, progress and transport controls on video.
        if (overlay) {
            Text(session.title, color = Color.White, fontSize = 20.sp, modifier = Modifier.align(Alignment.TopStart)
                .fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .79f), Color.Transparent)))
                .padding(horizontal = 22.dp, vertical = 17.dp))
            Column(
                Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .91f))))
                    .padding(horizontal = 22.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    WebAction("上一集", { model.stepEpisode(-1) }, controlFocus(PlaybackControl.Previous), ButtonLook.HeroOutline, enabled = previousEnabled)
                    WebAction("下一集", { model.stepEpisode(1) }, controlFocus(PlaybackControl.Next), ButtonLook.HeroOutline, enabled = nextEnabled)
                    WebAction("倍速 " + rateLabel(model.rate), { showRate = true }, controlFocus(PlaybackControl.Rate), ButtonLook.HeroOutline)
                    if (hasAlternatives) WebAction("切换线路", { openLines(PlaybackControl.Lines) }, controlFocus(PlaybackControl.Lines),
                        ButtonLook.HeroOutline, enabled = !model.busy)
                    if (canSwitchLine) WebAction("重试", ::retry, controlFocus(PlaybackControl.Retry), ButtonLook.HeroOutline, enabled = !model.busy)
                    if (model.busy) Text("正在切集…", color = Color.White, fontSize = 13.sp)
                    else model.error?.let { Text(it, color = Color(0xffffa29e), fontSize = 13.sp) }
                }
                PlaybackTimeline(
                    position = position,
                    bufferedPosition = bufferedPosition,
                    duration = duration,
                    enabled = timelineEnabled,
                    focused = timelineFocused,
                    onFocusChange = { timelineFocused = it },
                    currentPosition = { player.currentPosition },
                    onSeekTo = ::seekTo,
                    modifier = controlFocus(PlaybackControl.Timeline)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    WebAction("后退 10 秒", { seek(-SeekStepMs) }, controlFocus(PlaybackControl.Rewind), ButtonLook.HeroOutline, Glyph.Left, enabled = seekButtonsEnabled)
                    WebAction(
                        when { canSwitchLine -> "换线播放"; error != null -> "重试"; playing -> "暂停"; else -> "播放" }, ::toggle,
                        controlFocus(PlaybackControl.Play), ButtonLook.Hero, if (playing) Glyph.Pause else Glyph.Play,
                        enabled = !model.busy
                    )
                    WebAction("前进 10 秒", { seek(SeekStepMs) }, controlFocus(PlaybackControl.Forward), ButtonLook.HeroOutline, Glyph.Right, enabled = seekButtonsEnabled)
                    Text(
                        error?.message(hasAlternatives) ?: when (state) {
                            Player.STATE_BUFFERING -> "缓冲中…"
                            Player.STATE_ENDED -> "播放结束"
                            Player.STATE_IDLE -> "正在准备…"
                            else -> time(position) + " / " + time(duration)
                        },
                        modifier = Modifier.weight(1f), color = if (error == null) Color.White else Color(0xFFFFA29E), fontSize = 14.sp
                    )
                    WebAction("返回详情", onReturn, controlFocus(PlaybackControl.Return), ButtonLook.HeroOutline)
                }
            }
        }
    }

    if (showRate) TvDialog("播放速度", ::closeRates) {
        val rates = remember { TvPlaybackRates.associateWith { FocusRequester() } }
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            TvPlaybackRates.forEachIndexed { index, rate ->
                val selected = rate == model.rate
                WebAction(
                    rateLabel(rate), { model.changeRate(rate); closeRates() },
                    Modifier.focusRequester(rates.getValue(rate)).focusProperties {
                        left = TvPlaybackRates.getOrNull(index - 1)?.let(rates::getValue) ?: FocusRequester.Cancel
                        right = TvPlaybackRates.getOrNull(index + 1)?.let(rates::getValue) ?: FocusRequester.Cancel
                        up = FocusRequester.Cancel
                        down = FocusRequester.Cancel
                    },
                    if (selected) ButtonLook.Selected else ButtonLook.Outline
                )
            }
        }
        LaunchedEffect(rates) {
            awaitFrame()
            val target = rates[model.rate] ?: rates.getValue(TvPlaybackRates.first())
            runCatching { target.requestFocus() }
        }
    }
    if (showLines) PlaybackLinesDialog(
        options = lineOptions,
        preferAlternative = canSwitchLine,
        close = ::closeLines,
        select = { target ->
            closeLines()
            model.switchPlaybackLine(target)
        }
    )
    LaunchedEffect(player, overlay, showRate, showLines, focusRows) {
        if (!overlay) timelineFocused = false
        if (!showRate && !showLines) {
            awaitFrame()
            val focus = if (!overlay) hiddenFocus else focusRequesters.getValue(focusRows.restore(restoringFocus ?: lastFocused))
            runCatching { focus.requestFocus() }
            restoringFocus = null
        }
    }
}

@Composable
private fun PlaybackLinesDialog(
    options: List<PlaybackLineOption>,
    preferAlternative: Boolean,
    close: () -> Unit,
    select: (Selection) -> Unit
) {
    val cancelFocus = remember { FocusRequester() }
    val initialIndex = options.indexOfFirst { if (preferAlternative) !it.selected else it.selected }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val requesters = remember(options) { options.associate { it.selection to FocusRequester() } }
    TvDialog("切换播放线路", close) {
        Text("仅显示同一集可明确对应的线路。各线路分别保存播放进度。", color = web.secondary, fontSize = 14.sp)
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 230.dp),
            state = list,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(options, key = { it.selection.lineIndex }) { option ->
                val description = when {
                    option.selected -> "（当前线路）"
                    option.direct -> "（视频直链）"
                    else -> ""
                }
                WebAction(option.label + description, { if (option.selected) close() else select(option.selection) },
                    Modifier.fillMaxWidth().focusRequester(requesters.getValue(option.selection)).focusProperties {
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                        if (option == options.firstOrNull()) up = FocusRequester.Cancel
                        if (option == options.lastOrNull()) down = cancelFocus
                    },
                    if (option.selected) ButtonLook.Selected else ButtonLook.Outline)
            }
        }
        TvDialogActions {
            WebAction("取消", close, Modifier.focusRequester(cancelFocus).focusProperties {
                left = FocusRequester.Cancel
                right = FocusRequester.Cancel
                down = FocusRequester.Cancel
                val visibleIndex = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                options.getOrNull(visibleIndex ?: -1)?.let { up = requesters.getValue(it.selection) }
            })
        }
        LaunchedEffect(initialIndex, requesters) {
            if (options.isEmpty()) {
                awaitFrame()
                runCatching { cancelFocus.requestFocus() }
            } else {
                list.scrollToItem(initialIndex)
                awaitFrame()
                runCatching { requesters.getValue(options[initialIndex].selection).requestFocus() }
            }
        }
    }
}

@Composable
private fun PlaybackTimeline(
    position: Long,
    bufferedPosition: Long,
    duration: Long,
    enabled: Boolean,
    focused: Boolean,
    onFocusChange: (Boolean) -> Unit,
    currentPosition: () -> Long,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    fun fraction(value: Long): Float =
        if (duration > 0L) (value.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f

    var scrub by remember(enabled) { mutableStateOf<TimelineScrub?>(null) }
    val played = fraction(position)
    val buffered = fraction(bufferedPosition).coerceAtLeast(played)
    val cursor = fraction(scrub?.target ?: position)
    val accent = web.heroAction
    val seekFocus = enabled && focused

    Column(
        Modifier.fillMaxWidth().then(modifier)
            .semantics {
                contentDescription = "播放进度"
                progressBarRangeInfo = if (duration > 0L) ProgressBarRangeInfo(cursor, 0f..1f) else ProgressBarRangeInfo.Indeterminate
            }
            .onFocusChanged {
                if (!it.isFocused) scrub = null
                onFocusChange(it.isFocused)
            }
            .onPreviewKeyEvent { event ->
                if (!seekFocus) return@onPreviewKeyEvent false
                val delta = when (event.key) {
                    Key.DirectionLeft -> -SeekStepMs
                    Key.DirectionRight -> SeekStepMs
                    else -> return@onPreviewKeyEvent false
                }
                val native = event.nativeKeyEvent
                val active = scrub
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        if (native.repeatCount == 0) {
                            scrub = TimelineScrub(event.key, (currentPosition() + delta).coerceIn(0, duration), native.eventTime)
                        } else if (active?.key == event.key && native.eventTime - active.updatedAt >= SeekRepeatIntervalMs) {
                            val multiplier = seekHoldMultiplier(native.eventTime - native.downTime)
                            // Start at half the tap step, then double the distance at the same cadence.
                            val target = (active.target + delta / 2 * multiplier).coerceIn(0, duration)
                            scrub = active.copy(target = target, updatedAt = native.eventTime, holdMultiplier = multiplier)
                        }
                    }
                    KeyEventType.KeyUp -> if (active?.key == event.key) {
                        scrub = null
                        // Commit only on release: repeated real seeks would repeatedly buffer network media.
                        if (!native.isCanceled) onSeekTo(active.target)
                    }
                }
                true
            }
            .focusable(enabled)
    ) {
        Box(Modifier.fillMaxWidth().height(19.dp), contentAlignment = Alignment.CenterEnd) {
            if (seekFocus) Text(
                scrub?.let {
                    val action = if (it.key == Key.DirectionLeft) "快退至 " else "快进至 "
                    val speed = it.holdMultiplier?.takeIf { rate -> rate > 1 }?.let { rate -> "  ·  加速 ${rate}×" }.orEmpty()
                    action + time(it.target) + speed
                } ?: "← / → 单按跳过 10 秒，长按逐档加速",
                color = Color.White,
                fontSize = 13.sp
            )
        }
        Canvas(Modifier.fillMaxWidth().height(20.dp)) {
            val radius = (if (seekFocus) 7.dp else 4.dp).toPx()
            val trackHeight = (if (seekFocus) 7.dp else 4.dp).toPx()
            val width = (size.width - 2 * radius).coerceAtLeast(0f)
            val y = (size.height - trackHeight) / 2
            val corners = CornerRadius(trackHeight / 2)
            drawRoundRect(Color.White.copy(alpha = .24f), Offset(radius, y), Size(width, trackHeight), corners)
            if (buffered > played) {
                drawRoundRect(Color.White.copy(alpha = .45f), Offset(radius, y), Size(width * buffered, trackHeight), corners)
            }
            if (played > 0f) drawRoundRect(accent, Offset(radius, y), Size(width * played, trackHeight), corners)
            if (enabled) {
                val center = Offset(radius + width * cursor, size.height / 2)
                drawCircle(Color.White, radius, center)
                if (seekFocus) drawCircle(accent, radius - 2.dp.toPx(), center)
            }
        }
    }
}

internal fun rateLabel(rate: Float): String = rate.toString().removeSuffix(".0") + "×"

private fun time(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}
