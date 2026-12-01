# Cloudflare DNS on Nuvio Mobile for Android

Open **Settings → Network → Cloudflare DNS** to change the device preference. It defaults to off. The selected resolver takes effect when Android starts a new app process. If the active mode and saved preference differ, force stop Nuvio in Android's app settings and open it again.

**Test Cloudflare DNS** runs fresh A and AAAA queries for `example.com` over the app's DoH transport. It shows the outcome, attempt number, elapsed time, and the route that returned a valid reply for each record type. A network change clears the resolver cache and any diagnostic result. Run the test again on the new connection. To check playback, open a video and load a subtitle in the internal Media3 player.

## Connection coverage

- Add-on requests, the shared Android API client, Supabase, artwork, and notifications.
- Media3 HTTP playback, including HLS and DASH playlists and segments, parallel video and audio, subtitles, MIME and Matroska probes, and OpenSubtitles hash requests.
- Android downloads, HTTP Usenet indexer requests, and, in the Full distribution, APK updates and trailer retrieval and streaming.

Explicitly selected external players, the mpv native engine, Media3 RTSP, the native Usenet and BitTorrent engines, and links opened in a browser use their own network stacks. Android continues to control the device DNS configuration. With Cloudflare DNS off, clients use their existing resolution behavior.

## Resolver and attribution

The DoH clients connect to `https://cloudflare-dns.com/dns-query` through `1.1.1.1`, `1.0.0.1`, `2606:4700:4700::1111`, and `2606:4700:4700::1001`, in that order, with TLS validation for `cloudflare-dns.com`. Covered clients use only these routes for names while active. Literal addresses and localhost are handled locally. The resolver validates DNS replies, returns IPv4 before IPv6, and caches results for bounded lifetimes. Each diagnostic bypasses that cache.

Adapted from `CloudflareDns.kt`, `DnsDiagnostic.kt`, and `NvAndroidNetwork.kt` in Nuvio Native Legacy by Mauro Trindade under GPL-3.0. [Reference implementation and documentation](https://github.com/maurotrindade77/nuvio-plus/tree/8425838a2331fac9e5008087f24946d2f23cd23e/docs/features/dns-cloudflare)
