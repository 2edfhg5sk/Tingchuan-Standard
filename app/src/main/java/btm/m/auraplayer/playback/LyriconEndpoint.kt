// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import io.github.proify.lyricon.provider.LyriconFactory
import io.github.proify.lyricon.provider.ProviderLogo
import io.github.proify.lyricon.provider.ProviderMetadata

internal fun createLyricon(context: Context, logo: ProviderLogo?, metadata: ProviderMetadata) =
    LyriconFactory.createProvider(context, logo = logo, metadata = metadata)
