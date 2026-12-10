package com.nuvio.app.features.player

internal enum class PlaybackSourceAction { ReloadList, ConfirmSource }

internal expect fun recordPlaybackSourceAction(action: PlaybackSourceAction)
