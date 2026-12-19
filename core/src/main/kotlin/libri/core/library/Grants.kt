package libri.core.library

/**
 * Lasting permissions: one per file picked alone, one per folder. Past [MOST] Android silently drops the oldest and
 * those books stop opening, so Libri warns [ROOM] picks before and suggests a folder.
 */
object Grants {
    /** UriGrantsManagerService's limit per app. */
    const val MOST = 512
    const val ROOM = 24

    fun nearMost(kept: Int): Boolean = kept >= MOST - ROOM
}
