package com.nuvio.app.features.search

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.library.normalizeLibrarySearchText
import com.nuvio.app.features.tmdb.buildTmdbUrl
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json

/** Local history always comes first. Remote suggestions are scoped to the active search screen. */
internal fun mergeSearchSuggestions(query: String, history: List<String>, remote: List<String>): List<String> {
    val normalized = normalizeLibrarySearchText(query)
    if (normalized.length < 2) return emptyList()
    val localMatches = history.filter { normalizeLibrarySearchText(it).contains(normalized) }
    return (localMatches + remote).filter(String::isNotBlank)
        .distinctBy(::normalizeLibrarySearchText)
        .filterNot { normalizeLibrarySearchText(it) == normalized }
        .take(6)
}

internal class SearchSuggestionCache {
    private val entries = linkedMapOf<String, List<String>>()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetch(query: String, apiKey: String, language: String): List<String> {
        val clean = query.trim().take(96)
        val key = clean.lowercase()
        entries[key]?.let { return it }
        val target = buildTmdbUrl(
            endpoint = "search/multi",
            apiKey = apiKey.encodeURLParameter(),
            query = mapOf("query" to clean.encodeURLParameter(), "language" to language.encodeURLParameter(), "include_adult" to "false"),
        )
        val results = try {
            json.decodeFromString<SuggestionResponse>(httpGetText(target)).results
                .filter { !it.adult && (it.mediaType == "movie" || it.mediaType == "tv") }
                .mapNotNull { it.title ?: it.name }
                .take(6)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return emptyList()
        }
        currentCoroutineContext().ensureActive()
        if (entries.size >= 24) entries.remove(entries.keys.first())
        entries[key] = results
        return results
    }
}

@Serializable
private data class SuggestionResponse(val results: List<SuggestionTitle> = emptyList())

@Serializable
private data class SuggestionTitle(
    @SerialName("media_type") val mediaType: String = "",
    val adult: Boolean = true,
    val title: String? = null,
    val name: String? = null,
)
