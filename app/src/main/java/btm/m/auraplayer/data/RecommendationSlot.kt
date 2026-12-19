// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** These slots are shortcuts to playlists chosen by the listener, not chart aliases.
 * Never infer ownership or a recommendation feed from a playlist's display name. */
internal enum class RecommendationSlot(val provider: String, val tab: Int, val title: String) {
    KUWO_DAILY(KW, 3, "每日推荐"),
    KUWO_GUESS(KW, 4, "猜你喜欢");

    fun preference(owner: String): String {
        require(owner.isNotBlank())
        return "linked.$name.${CloudMetadataCache.digest("$provider:$owner")}"
    }

    fun resolve(profile: MemberProfile?, selected: String?): AccountList? {
        if (profile == null || profile.id.isBlank() || selected.isNullOrBlank()) return null
        return profile.lists?.singleOrNull { it.key == selected && !it.liked && it.id.isNotBlank() }
    }

    companion object {
        fun forPlatform(id: String) = entries.filter { it.provider == id }
    }
}
