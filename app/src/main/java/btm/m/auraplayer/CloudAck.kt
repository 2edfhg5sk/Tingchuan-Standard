package btm.m.auraplayer

internal fun requireCloudAck(accepted: Boolean) {
    if (!accepted) throw java.io.IOException("CLOUD_WRITE_REJECTED")
}

// A concurrent write to another track may already have finished.
internal fun restoreMutedKey(current: Set<String>, before: Set<String>, key: String): Set<String> =
    if (key in before) current + key else current - key
