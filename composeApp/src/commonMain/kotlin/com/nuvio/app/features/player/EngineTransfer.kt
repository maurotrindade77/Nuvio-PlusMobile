package com.nuvio.app.features.player

import androidx.compose.runtime.staticCompositionLocalOf
import io.ktor.http.Url

internal enum class EngineRoute { Direct, ScopedHttp, Descriptor, Unsupported }
internal enum class TransferBlock(val explanation: String) {
    Opening("Aguarde o motor de reprodução."),
    Local("A sessão não confirmou a origem local. Selecione outra fonte."),
    Permission("Selecione o arquivo novamente para autorizar a leitura."),
    Manifest("Use ExoPlayer para manter a proteção dos recursos da transmissão."),
    Transport("O outro motor não aceita este protocolo. Escolha outra fonte."),
}

internal data class EngineTransfer(
    val target: AndroidPlaybackEngine?,
    val route: EngineRoute,
    val block: TransferBlock? = null,
)

internal val LocalSoftwareRecovery = staticCompositionLocalOf { false }
internal val LocalOwnedTorrent = staticCompositionLocalOf { false }

internal fun remoteMedia(url: String): Boolean {
    if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
    val parsed = runCatching { Url(url) }.getOrNull() ?: return false
    val host = parsed.host.lowercase().trim('[', ']', '.')
    return parsed.user == null && parsed.password == null && host.isNotBlank() &&
        host != "localhost" && !host.endsWith(".localhost") && !host.startsWith("127.") &&
        host !in setOf("::1", "::", "0.0.0.0") && !host.startsWith("::ffff:") &&
        !host.all { it.isDigit() } && !host.startsWith("0x")
}

internal fun requiresManifestReader(url: String, type: String? = null): Boolean {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    return path.endsWith(".m3u8") || path.endsWith(".mpd") ||
        type?.lowercase() in setOf("hls", "dash", "application/dash+xml", "application/x-mpegurl", "application/vnd.apple.mpegurl")
}

internal fun PlayerScreenRuntime.engineTransfer(): EngineTransfer {
    fun deny(block: TransferBlock) = EngineTransfer(null, EngineRoute.Unsupported, block)
    val current = playerController?.playbackEngine?.takeUnless { it == AndroidPlaybackEngine.Auto }
        ?: return deny(TransferBlock.Opening)
    val url = activeSourceUrl
    val target = current.switchTarget
    val audio = activeSourceAudioUrl
    if (!audio.isNullOrBlank() && !remoteMedia(audio) && !audio.startsWith("file:///")) return deny(TransferBlock.Local)
    val route = when {
        activeTorrentInfoHash != null -> if (ownsTorrentRoute()) EngineRoute.Direct else return deny(TransferBlock.Local)
        url.startsWith("file:///") || (url.startsWith("/") && !url.startsWith("//")) -> EngineRoute.Direct
        url.startsWith("content://") -> if (playerController?.canReadContent(url) == true)
            EngineRoute.Descriptor else return deny(TransferBlock.Permission)
        remoteMedia(url) -> {
            val type = activeSourceResponseHeaders.entries.firstOrNull { it.key.equals("content-type", true) }?.value
            if (target == AndroidPlaybackEngine.Libmpv && (requiresManifestReader(url, activeStreamType) ||
                    requiresManifestReader(url, type?.substringBefore(';')) || playbackSnapshot.isLive)
            ) return deny(TransferBlock.Manifest)
            EngineRoute.ScopedHttp
        }
        url.startsWith("http", true) -> return deny(TransferBlock.Local)
        else -> return deny(TransferBlock.Transport)
    }
    return EngineTransfer(target, route)
}
