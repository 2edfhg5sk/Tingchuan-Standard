// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import btm.m.auraplayer.playback.NowPlayingConfig

/** Ephemeral player overrides. Never write this copy back to NowPlayingSettings. */
internal fun NowPlayingConfig.forPowerMode(reduced: Boolean): NowPlayingConfig =
    if (!reduced) this else copy(
        appleMusicAnimatedCover = false,
        albumAnimatedCover = false,
        artistAnimatedCover = false,
        spatialCover = false,
        spatialLyrics = false,
        coverflowParallax = false,
        tiledParallax = false,
        fullscreenGlass = false,
        weatherSettings = weatherSettings.copy(enabled = false),
        weather = if (weatherSettings.enabled) btm.m.auraplayer.playback.PlayerWeather.NONE else weather,
    )
