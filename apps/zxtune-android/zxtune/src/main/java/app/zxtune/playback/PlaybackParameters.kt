package app.zxtune.playback

/**
 * Reserved Bundle keys shared by the playback service and its in-process adapters.
 * They are transport metadata, never engine properties.
 */
internal object PlaybackParameters {
    const val KEY_PLAYBACK_ID = "app.zxtune.playback.playback_id"
    const val KEY_TIMELINE = "app.zxtune.playback.timeline"
    const val KEY_ADVANCES = "app.zxtune.playback.advances"
}
