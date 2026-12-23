package libri.core.sync

import libri.core.platform.PlayerState

/** What the player is asked for as listening in the book begins or moves to another place: apart from the screen, so it is tested. */
object VoiceStep {
    enum class Way {
        /** The player holds the audiobook: moved to the place. */
        SEEK,
        /** It is empty or holds another one, whose place is not to be touched: the audiobook opened at the place. */
        LOAD,
    }

    fun way(player: PlayerState, audioId: String): Way = if (player.id == audioId && player.count > 0) Way.SEEK else Way.LOAD

    /**
     * Whether the reader wants it playing: as the player says once it holds the audiobook and nothing is on its way to it
     * (`moving`), so a pause from the headphones counts too; till then as last asked for (`wanted`).
     */
    fun wants(player: PlayerState, audioId: String, moving: Boolean, wanted: Boolean): Boolean =
        if (moving || way(player, audioId) == Way.LOAD) wanted else player.playing
}
