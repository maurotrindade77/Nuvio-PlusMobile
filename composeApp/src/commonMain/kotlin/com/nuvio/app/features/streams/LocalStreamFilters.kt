package com.nuvio.app.features.streams

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.mobilePlayback
import com.nuvio.app.opaque
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.nuvio.app.core.ui.NuvioDropdownChip
import com.nuvio.app.core.ui.NuvioDropdownOption
import com.nuvio.app.features.player.SubtitleLanguageMatching
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private const val UNKNOWN = "?"
private const val DUBBED = "dub"
private const val LANGUAGE_LABEL = "portugu[eê]s|portuguese|ingl[eê]s|english|espanhol|spanish|español|french|japanese|pt[-_.]br|pt[-_.]pt|en[-_.]us|en[-_.]gb"
private val streamUrl = Regex("""(?:https?|rtsp|magnet|torrent):\S+""")
private val negatedLabel = Regex("""\b(?:sem|não|not|no)\s+(?:dublad[oa]|dubbed|legendad[oa]|subbed)(?:\s+(?:em |in )?(?:$LANGUAGE_LABEL))?\b""")
private val subtitleLabel = Regex("""\b(?:legendas?|legendad[oa]|subtitles?|subbed)\s*(?:[:=]|\bem\b|\bin\b)?\s*[\[(]?\s*(?:$LANGUAGE_LABEL)(?!\p{L})""")
private val dubbed = Regex("""(?<![\p{L}\p{N}])(?:dublad[oa]|dubbed)(?![\p{L}\p{N}])""")
private val markedAudio = Regex("""(?:\b[aá]udio\s*[:=]?\s*|\bdublad[oa]\s+(?:em\s+)?|[\[(]\s*)($LANGUAGE_LABEL)(?!\p{L})""")
private val standaloneLocale = Regex("""(?<![a-z0-9])(?:pt[-_]br|pt[-_]pt|en[-_]us|en[-_]gb)(?![a-z0-9])""")
private val resolutionTag = Regex("""(?<![a-z0-9])(?:[0-9]{3,4}x[0-9]{3,4}|[0-9]{3,4}p|4k|8k)(?![a-z0-9])""")

internal data class StreamFilterValues(
    val audio: Set<String>,
    val subtitles: Set<String>,
    val resolution: String,
    val format: String,
    val size: String,
)

private val fileFormat = Regex("""(?<![a-z0-9])(mkv|mp4|m4v|avi|webm|mov|m3u8|mpd|ts)(?![a-z0-9])""")
private const val GIB = 1_073_741_824L

private fun sizeGroup(bytes: Long?): String = when {
    bytes == null || bytes <= 0 -> UNKNOWN
    bytes <= GIB -> "≤ 1 GiB"
    bytes <= 5 * GIB -> "1–5 GiB"
    bytes <= 10 * GIB -> "5–10 GiB"
    else -> "> 10 GiB"
}

internal fun StreamItem.filterValues(): StreamFilterValues {
    // Label interpretation follows the TCL C12 manual stream filters, with Mobile subtitle filters retained.
    val raw = clientResolve?.stream?.raw
    val parsed = raw?.parsed
    val labels = listOfNotNull(name, title, description, behaviorHints.filename, raw?.filename)
        .map { negatedLabel.replace(streamUrl.replace(it.take(2048).lowercase(), " "), " ") }
    val audio = parsed?.languages.orEmpty().mapNotNull(::streamAudioLanguage).toMutableSet()
    if (audio.isEmpty()) {
        for (label in labels) {
            val audioOnly = subtitleLabel.replace(label, " ")
            markedAudio.findAll(audioOnly).mapNotNullTo(audio) { streamAudioLanguage(it.groupValues[1]) }
            standaloneLocale.findAll(audioOnly).mapNotNullTo(audio) { streamAudioLanguage(it.value) }
        }
    }
    if (labels.any(dubbed::containsMatchIn)) audio += DUBBED
    val subtitles = externalSubtitles.map { it.language.trim().lowercase() }.filter { it.isNotBlank() && it != "und" }.toSet()
    val structured = resolutionValues(listOfNotNull(parsed?.resolution, parsed?.quality).map(String::lowercase)) +
        listOfNotNull(parsed?.resolution?.trim()?.toIntOrNull()?.takeIf { it in 120..8640 })
    val height = structured.ifEmpty { resolutionValues(labels) }.singleOrNull()
    val videoResolution = height?.let { "${it}p" } ?: UNKNOWN
    val filename = behaviorHints.filename ?: raw?.filename
    val format = filename?.substringAfterLast('.', "")?.lowercase()?.let { fileFormat.matchEntire(it)?.value }
        ?: labels.flatMap { fileFormat.findAll(it).map { match -> match.value } }.distinct().singleOrNull()
    val bytes = behaviorHints.videoSize?.takeIf { it > 0 } ?: raw?.size
    return StreamFilterValues(
        audio.ifEmpty { setOf(UNKNOWN) }, subtitles.ifEmpty { setOf(UNKNOWN) }, videoResolution,
        format?.uppercase() ?: UNKNOWN, sizeGroup(bytes),
    )
}

private fun streamAudioLanguage(label: String): String? {
    val normalized = SubtitleLanguageMatching.normalizeLanguageCode(label.replace('.', '-'))
    return when (normalized) {
        "português" -> "pt"
        "inglês", "ingles" -> "en"
        else -> normalized.substringBefore('-').takeIf { it.length == 2 && it.all(Char::isLetter) }
    }
}

private fun resolutionValues(labels: List<String>): Set<Int> = labels.asSequence()
    .flatMap { resolutionTag.findAll(it) }
    .mapNotNull {
        when (it.value) {
            "4k" -> 2160
            "8k" -> 4320
            else -> it.value.substringAfter('x').removeSuffix("p").toIntOrNull()?.takeIf { height -> height in 120..8640 }
        }
    }.toSet()

@Serializable
internal data class LocalStreamFilter(
    val audio: String = "",
    val subtitle: String = "",
    val resolution: String = "",
    val format: String = "",
    val size: String = "",
) {
    fun matches(values: StreamFilterValues): Boolean =
        (audio.isEmpty() || audio in values.audio) &&
            (subtitle.isEmpty() || subtitle in values.subtitles) &&
            (resolution.isEmpty() || resolution == values.resolution) &&
            (format.isEmpty() || format == values.format) &&
            (size.isEmpty() || size == values.size)
}

internal data class StreamFilterCounts(
    val audio: Map<String, Int>,
    val subtitles: Map<String, Int>,
    val resolutions: Map<String, Int>,
    val formats: Map<String, Int>,
    val sizes: Map<String, Int>,
)

/** Each count applies the other selected filters to the uncut group results. */
internal fun localStreamFilterCounts(values: List<StreamFilterValues>, filter: LocalStreamFilter): StreamFilterCounts {
    val audioScope = filter.copy(audio = "")
    val subtitleScope = filter.copy(subtitle = "")
    val resolutionScope = filter.copy(resolution = "")
    return StreamFilterCounts(
        audio = values.filter(audioScope::matches).flatMap { it.audio }.groupingBy { it }.eachCount(),
        subtitles = values.filter(subtitleScope::matches).flatMap { it.subtitles }.groupingBy { it }.eachCount(),
        resolutions = values.filter(resolutionScope::matches).map { it.resolution }.groupingBy { it }.eachCount(),
        formats = values.filter(filter.copy(format = "")::matches).groupingBy { it.format }.eachCount(),
        sizes = values.filter(filter.copy(size = "")::matches).groupingBy { it.size }.eachCount(),
    )
}

internal fun titleFilterKey(owner: String, type: String, parent: String?, video: String): String =
    owner + "." + opaque(type + ":" + (parent?.takeIf { it.isNotBlank() } ?: video))

internal fun LocalStreamFilter.encodePreference(): String? =
    if (this == LocalStreamFilter()) null else Json.encodeToString(LocalStreamFilter.serializer(), this)

internal fun decodeFilterPreference(payload: String?): LocalStreamFilter =
    payload?.let { runCatching { Json.decodeFromString(LocalStreamFilter.serializer(), it) }.getOrNull() }
        ?: LocalStreamFilter()

@Composable
internal fun rememberLocalStreamFilter(state: StreamsUiState): Pair<LocalStreamFilter, (LocalStreamFilter) -> Unit> {
    val key = state.filterKey
    var filter by remember(key, state.requestToken) {
        mutableStateOf(decodeFilterPreference(key?.let { mobilePlayback?.readTitleFilter(it) }))
    }
    return filter to { updated ->
        filter = updated
        if (key != null) mobilePlayback?.writeTitleFilter(key, updated.encodePreference())
    }
}

@Composable
internal fun LocalStreamFilterBar(
    groups: List<AddonStreamGroup>,
    filter: LocalStreamFilter,
    onChanged: (LocalStreamFilter) -> Unit,
) {
    val values = remember(groups) { groups.flatMap { group -> group.streams.map(StreamItem::filterValues) } }
    if (values.isEmpty() && filter == LocalStreamFilter()) return
    val counts = remember(values, filter) { localStreamFilterCounts(values, filter) }
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (filter != LocalStreamFilter()) {
            FilterChip(
                selected = false,
                onClick = { onChanged(LocalStreamFilter()) },
                label = { Text(stringResource(Res.string.compose_search_clear)) },
            )
        }
        StreamFilterChip(stringResource(Res.string.stream_filter_audio), filter.audio, counts.audio) {
            onChanged(filter.copy(audio = it))
        }
        StreamFilterChip(stringResource(Res.string.stream_filter_subtitle), filter.subtitle, counts.subtitles) {
            onChanged(filter.copy(subtitle = it))
        }
        StreamFilterChip(stringResource(Res.string.stream_filter_resolution), filter.resolution, counts.resolutions) {
            onChanged(filter.copy(resolution = it))
        }
        StreamFilterChip(stringResource(Res.string.stream_filter_format), filter.format, counts.formats) {
            onChanged(filter.copy(format = it))
        }
        StreamFilterChip(stringResource(Res.string.stream_filter_size), filter.size, counts.sizes) {
            onChanged(filter.copy(size = it))
        }
    }
}

@Composable
private fun StreamFilterChip(label: String, selected: String, counts: Map<String, Int>, set: (String) -> Unit) {
    val unknown = stringResource(Res.string.generic_unknown)
    val dubbedLabel = stringResource(Res.string.stream_filter_dubbed)
    fun valueLabel(value: String) = when (value) {
        UNKNOWN -> unknown
        DUBBED -> dubbedLabel
        else -> value
    }
    val options = if (selected.isNotEmpty() && selected !in counts) counts + (selected to 0) else counts
    NuvioDropdownChip(
        title = label,
        label = if (selected.isEmpty()) label else "$label · ${valueLabel(selected)}",
        options = listOf(NuvioDropdownOption("", stringResource(Res.string.collections_tab_all))) +
            options.entries.sortedBy { it.key }.map { (value, count) ->
                NuvioDropdownOption(value, "${valueLabel(value)} ($count)")
            },
        selectedKey = selected,
        onSelected = { set(it.key) },
    )
}
