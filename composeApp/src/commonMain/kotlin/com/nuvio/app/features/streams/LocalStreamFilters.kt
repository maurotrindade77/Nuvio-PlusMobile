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
import com.nuvio.app.core.ui.NuvioDropdownChip
import com.nuvio.app.core.ui.NuvioDropdownOption
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private const val UNKNOWN = "?"
private const val DUBBED = "dub"
private val dubbed = Regex("""\b(dublado|dubbed)\b""", RegexOption.IGNORE_CASE)
private val resolution = Regex("""\b(4320p|2160p|1080p|720p|576p|480p|360p|4k|8k)\b""", RegexOption.IGNORE_CASE)

internal data class StreamFilterValues(val audio: Set<String>, val subtitles: Set<String>, val resolution: String)

internal fun StreamItem.filterValues(): StreamFilterValues {
    val parsed = clientResolve?.stream?.raw?.parsed
    val label = listOfNotNull(name, title, description).joinToString(" ")
    val audio = parsed?.languages.orEmpty().map { it.trim().lowercase() }.filter(String::isNotEmpty).toMutableSet()
    if (dubbed.containsMatchIn(label)) audio += DUBBED
    val subtitles = externalSubtitles.map { it.language.trim().lowercase() }.filter { it.isNotBlank() && it != "und" }.toSet()
    val videoResolution = (parsed?.resolution?.takeIf(String::isNotBlank) ?: resolution.find(label)?.value)
        ?.trim()?.lowercase().let {
            when (it) {
                "4k" -> "2160p"
                "8k" -> "4320p"
                null -> UNKNOWN
                else -> it
            }
        }
    return StreamFilterValues(audio.ifEmpty { setOf(UNKNOWN) }, subtitles.ifEmpty { setOf(UNKNOWN) }, videoResolution)
}

internal data class LocalStreamFilter(
    val audio: String = "",
    val subtitle: String = "",
    val resolution: String = "",
) {
    fun matches(values: StreamFilterValues): Boolean =
        (audio.isEmpty() || audio in values.audio) &&
            (subtitle.isEmpty() || subtitle in values.subtitles) &&
            (resolution.isEmpty() || resolution == values.resolution)
}

internal data class StreamFilterCounts(
    val audio: Map<String, Int>,
    val subtitles: Map<String, Int>,
    val resolutions: Map<String, Int>,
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
    )
}

@Composable
internal fun rememberLocalStreamFilter(requestToken: String?): Pair<LocalStreamFilter, (LocalStreamFilter) -> Unit> {
    var filter by remember(requestToken) { mutableStateOf(LocalStreamFilter()) }
    return filter to { filter = it }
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
        StreamFilterChip(stringResource(Res.string.stream_filter_audio), filter.audio, counts.audio) {
            onChanged(filter.copy(audio = it))
        }
        StreamFilterChip(stringResource(Res.string.stream_filter_subtitle), filter.subtitle, counts.subtitles) {
            onChanged(filter.copy(subtitle = it))
        }
        StreamFilterChip(stringResource(Res.string.stream_filter_resolution), filter.resolution, counts.resolutions) {
            onChanged(filter.copy(resolution = it))
        }
        if (filter != LocalStreamFilter()) {
            FilterChip(
                selected = false,
                onClick = { onChanged(LocalStreamFilter()) },
                label = { Text(stringResource(Res.string.compose_search_clear)) },
            )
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
