# Cloudflare DNS on Nuvio Mobile for Android

Open **Settings → Network → Cloudflare DNS** to change the device preference. It defaults to off. Android applies the selected resolver when it starts a new app process. The settings page shows the effective mode and indicates a pending restart when the saved preference differs. Force stop Nuvio in Android's app settings and open it again to apply the saved mode.

**Test Cloudflare DNS** runs fresh A and AAAA queries in parallel for `example.com`, including while app connections use Android system DNS. The test leaves the saved and effective modes as they are. It shows the overall duration and the state, duration, and responding DoH server of each family. An alternate server is labeled when it responds. The summary reports **Working** for two answers with addresses, **No addresses** for two valid empty replies, **No response** for two invalid or missing replies, and **Partial result** for the remaining combinations. An explicit test bypasses the app's DNS cache and has its own eight-second budget. Traffic in system mode keeps using the existing clients. Only one diagnostic runs at a time. A network change clears the result and makes the test available again after cancellation finishes.

## Resolution and network changes

A monotonic deadline is created when a lookup enters the app resolver. Queue admission, a shared lookup, each DoH route and a single recovery attempt all use that deadline. The DNS budget covers resolution. HTTP connection, media buffering and playback have their own timeouts.

| Stage | Maximum |
| --- | --- |
| Entire app DNS lookup, including recovery | 8,000 ms |
| Admission to a hostname slot | 750 ms within the remaining budget |
| Waiting for a replacement default network | 1,000 ms within the remaining budget |
| Each DoH route attempt | 1,000 ms within the remaining budget |
| The other family after receiving a usable address | 300 ms within the remaining budget |
| Recovery on a replacement generation | One attempt |

A network change retires the previous resolver and invalidates its cache and diagnostic. Active workers and queued or shared callers are released from the retired generation. The original calling thread may wait for the replacement network using a condition that releases the session lock. A second network change ends the retry. Failed requests in the current generation use their original error. Cancelled family requests cancel only their own OkHttp call. A retired generation also closes its dedicated DoH transports.

The resolver admits 24 distinct active names and up to 24 waiting names. Calls for one name share a lookup, with each caller enforcing its own deadline. The transport executor has at most 26 workers and a 50-task queue. Unused workers expire after 15 seconds, and closing the generation shuts down its pool. Queue capacity and admission expiry allow a subsequent request to try again immediately. The cache has 256 entries, a positive/CNAME TTL cap of 300 seconds, an authoritative SOA negative cap of 60 seconds and a five-second cap for usable answers from an incomplete lookup. A validated empty reply, NXDOMAIN and transport failure retain their separate meanings.

## Connection coverage

- Add-ons, the shared Android API client, Supabase, artwork and notifications.
- Media3 HTTP sources use `PlayerPlaybackNetworking`, including HLS/DASH playlists and segments and parallel video and audio. Subtitle files, MIME and Matroska probes, and OpenSubtitles byte ranges use the selected Android resolver.
- Android downloads, HTTP Usenet indexer requests and the Full distribution's APK updater and trailer retrieval and streaming.

External players, the native mpv engine, Media3 RTSP, native Usenet and BitTorrent engines, and links opened in a browser use their own network stacks. Android controls the device DNS configuration. The app's strict Cloudflare mode uses the specified DoH endpoints and bypasses HTTP proxy resolution for integrated clients.

## Transport and attribution

The DoH client sends binary DNS to `https://cloudflare-dns.com/dns-query`. It tries `1.1.1.1`, `1.0.0.1`, `2606:4700:4700::1111`, and `2606:4700:4700::1001` in order, bootstraps with those IPs and validates TLS for `cloudflare-dns.com`. Literal addresses and localhost are handled locally. DNS wire validation includes the transaction ID, question, response flags, reply code and applicable CNAME chain. The app returns available IPv4 addresses before IPv6 addresses.

Adapted from `CloudflareDns.kt`, `DnsDiagnostic.kt`, and `NvAndroidNetwork.kt` in Nuvio Native Legacy by Mauro Trindade under GPL-3.0. [Reference implementation and documentation](https://github.com/maurotrindade77/nuvio-plus/tree/8425838a2331fac9e5008087f24946d2f23cd23e/docs/features/dns-cloudflare)

## Regression evidence

Baseline `884fa1a25f5f0721dc9caefb44b774a6553d655a` on `android-dns-robustness`.

| Criterion | Automated evidence |
| --- | --- |
| Single retry, no replacement, second change, stale results, active/queued/shared callers, ordinary DNS errors and interruption | `CloudflareDnsRecoveryTest` |
| Original deadline through admission, loss and retry | `CloudflareDnsRecoveryTest.recoveryOnlyUsesTheRemainderOfTheOriginalBudget` advances a monotonic test clock. The retried A and AAAA calls each get 250 ms of the original eight seconds. |
| Admission and shared waits, five-second partial cache, worker termination and diagnostic wall time | `CloudflareDnsBudgetTest`. The real-time admission tests use 75 ms deadlines and allow up to 500 ms for scheduling, below the ordinary 750 ms queue wait. |
| Cancellation of the matching HTTP call, unaffected concurrent requests, and recovery of transport resources | `CloudflareDnsCancellationTest` exercises the production OkHttp transport with MockWebServer and records cancellation, request completion and the number of remaining calls. |
| IPv4/IPv6 selection, fallback routes, mismatched DNS reply, empty and negative answers, cache and system mode | `CloudflareDnsTest` and `DnsHttpConnectionTest` |
| All 16 combinations, status invalidation and one test in flight | `CloudflareDnsDiagnosticTest` |
| Default-mode test and retry, pending restart, alternate route label and callback lifecycle | `AndroidDnsSettingsTest` uses a fake diagnostic flow. `CloudflareDnsNetworkCallbackTest` uses Robolectric network callbacks and a fake transport. |

The GitHub workflow runs the tests with JDK 21 and the Full Android distribution. The following are the relevant Gradle targets and properties. See the workflow for the broader regression filters, SDK setup, JVM flags and APK verification.

```bash
./gradlew :composeApp:testAndroidHostTest \
  --tests 'com.nuvio.app.core.network.CloudflareDns*' \
  --tests 'com.nuvio.app.core.network.DnsHttpConnectionTest' \
  --tests 'com.nuvio.app.features.settings.AndroidDnsSettingsTest' \
  -Pnuvio.android.distribution=full -Pnuvio.ios.distribution=appstore
./gradlew :androidApp:assembleFullBenchmark \
  -Pnuvio.android.distribution=full -Pnuvio.ios.distribution=appstore \
  -Pnuvio.android.performanceTest=true
```

## Physical-device validation

For every pass, record the app revision, handset and Android version, active mode, network type, DNS result per family, returned server address, per-family duration and total duration. Record catalog and playback outcomes separately from DNS elapsed time. Use the explicit diagnostic to generate fresh DNS queries. For catalog and playback checks, force stop and reopen the app and use a previously unused hostname or controlled test data to avoid in-process caches and reused HTTP connections. Keep the same catalog, video, add-on and starting conditions when comparing passes.

1. After a new process start in system mode, open a catalog with multiple add-ons and images. Run the diagnostic and verify that the settings page still shows system mode. Enable Cloudflare, force stop, reopen, and repeat in Cloudflare mode.
2. In Media3, open HLS and DASH videos with external subtitles. Record the first frame and subtitle rendering with a controlled test source.
3. Start the diagnostic and switch between Wi-Fi and cellular data. Check that the previous result is cleared. Retry and record the new result. Repeat the switch during the first request for an uncached video hostname with a controlled delayed response to exercise the retry window. Record separate results with and without a replacement network.
4. On a controlled test network, temporarily block TCP port 443 to `1.1.1.1`. Start a fresh process, run the test and capture the alternate server shown. Repeat with the first two destinations blocked on an IPv6-capable network to exercise `2606:4700:4700::1111`, and with the first three blocked to exercise `2606:4700:4700::1001`. Restore the network rules and confirm that the preferred route responds again.
5. For IPv6 transport, record the IPv6 DoH server shown in the diagnostic and, when available, corroborate the connection with the test network's connection logs. A returned AAAA record describes a DNS answer. The responding server address establishes the transport family.
