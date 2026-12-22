package com.usbboost.app

/**
 * Which player the boost follows.
 *
 * Spotify and YouTube Music announce their audio session, so effects attach to
 * that player alone. The YouTube app never announces one, so the only way to
 * reach it without a PC is the phone's whole output mix (session 0).
 */
enum class MusicSource(val packageName: String) {
    /** Also covers any other player that announces its session. */
    SPOTIFY("com.spotify.music"),
    YOUTUBE_MUSIC("com.google.android.apps.youtube.music"),
    YOUTUBE("com.google.android.youtube");

    companion object {
        fun fromKey(key: String?): MusicSource = entries.firstOrNull { it.name == key } ?: SPOTIFY

        fun fromPackage(packageName: String?): MusicSource? =
            entries.firstOrNull { it.packageName == packageName }
    }
}
