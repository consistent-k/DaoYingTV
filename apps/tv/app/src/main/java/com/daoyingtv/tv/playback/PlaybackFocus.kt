package com.daoyingtv.tv.playback

internal enum class PlaybackControl { Previous, Next, Rate, Lines, Retry, Timeline, Rewind, Play, Forward, Return }

internal data class PlaybackFocusLinks(
    val left: PlaybackControl? = null,
    val right: PlaybackControl? = null,
    val up: PlaybackControl? = null,
    val down: PlaybackControl? = null
)

/** Route by logical rows, skipping unavailable controls instead of using geometry across the overlay. */
internal data class PlaybackFocusRows(
    val upper: List<PlaybackControl>,
    val lower: List<PlaybackControl>,
    val timelineEnabled: Boolean
) {
    val available: List<PlaybackControl> get() = upper + lower + listOfNotNull(PlaybackControl.Timeline.takeIf { timelineEnabled })

    fun restore(preferred: PlaybackControl): PlaybackControl =
        preferred.takeIf { it in available } ?: defaultControl(lower, PlaybackControl.Play)

    fun links(control: PlaybackControl, lastUpper: PlaybackControl, lastLower: PlaybackControl): PlaybackFocusLinks {
        val upperTarget = target(upper, lastUpper, PlaybackControl.Rate)
        val lowerTarget = target(lower, lastLower, PlaybackControl.Play)
        val timeline = PlaybackControl.Timeline.takeIf { timelineEnabled }
        if (control == timeline) return PlaybackFocusLinks(up = upperTarget, down = lowerTarget)
        val row = when (control) {
            in upper -> upper
            in lower -> lower
            else -> return PlaybackFocusLinks()
        }
        val index = row.indexOf(control)
        return PlaybackFocusLinks(
            left = row.getOrNull(index - 1),
            right = row.getOrNull(index + 1),
            up = if (row == lower) timeline ?: upperTarget else null,
            down = if (row == upper) timeline ?: lowerTarget else null
        )
    }

    private fun target(row: List<PlaybackControl>, preferred: PlaybackControl, fallback: PlaybackControl) =
        preferred.takeIf { it in row } ?: defaultControl(row, fallback)

    // Both rows always contain a usable control (rate and return respectively).
    private fun defaultControl(row: List<PlaybackControl>, fallback: PlaybackControl) =
        fallback.takeIf { it in row } ?: row.first()
}
