package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.library.normalizeLibrarySearchText
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_search_clear
import nuvio.composeapp.generated.resources.downloads_search
import nuvio.composeapp.generated.resources.downloads_search_close
import org.jetbrains.compose.resources.stringResource

private val episodeQuery = Regex("""(?:[st](\d{1,6}))?(?:e(\d{1,6}))?""")

// Match episode numbers exactly so T2E1 does not include T2E10. Only search
// user-visible metadata, never URLs, credentials, file paths or private headers.
internal fun List<DownloadItem>.searchDownloads(query: String): List<DownloadItem> {
    val normalized = normalizeLibrarySearchText(query)
    if (normalized.isEmpty()) return this
    val words = mutableListOf<String>()
    val numbers = mutableListOf<Pair<Int?, Int?>>()
    for (term in normalized.split(' ')) {
        val code = episodeQuery.matchEntire(term)
        if (code == null) words.add(term)
        else numbers.add(code.groupValues[1].toIntOrNull() to code.groupValues[2].toIntOrNull())
    }
    return filter { item ->
        if (!numbers.all { (season, episode) ->
                (season == null || season == item.seasonNumber) && (episode == null || episode == item.episodeNumber)
            }
        ) return@filter false
        if (words.isEmpty()) return@filter true
        val title = normalizeLibrarySearchText(
            listOfNotNull(item.title, item.episodeTitle, item.activeSubtitle(inShowPage = true)).joinToString(" "),
        )
        words.all(title::contains)
    }.sortedWith(compareBy({ it.title }, { it.seasonNumber }, { it.episodeNumber }))
}

@Composable
internal fun DownloadSearchField(query: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth()
            .background(MaterialTheme.nuvio.colors.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .focusRequester(focus),
        singleLine = true,
        placeholder = { Text(stringResource(Res.string.downloads_search)) },
        leadingIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Res.string.downloads_search_close))
            }
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Rounded.Close, stringResource(Res.string.compose_search_clear))
                }
            }
        },
    )
    LaunchedEffect(focus) { focus.requestFocus() }
}
