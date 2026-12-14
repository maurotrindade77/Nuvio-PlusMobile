package com.nuvio.app.features.player

internal enum class PlaybackSourceAction { ReloadList, ConfirmSource, RecoverSource, ManifestUnavailable, StartTorrent, TorrentFailed }

internal expect fun recordPlaybackSourceAction(action: PlaybackSourceAction)
