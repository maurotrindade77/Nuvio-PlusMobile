package com.nuvio.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.nuvio.app.features.catalog.nextCatalogPaginationState
import com.nuvio.app.features.streams.supportsStream
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.ui.LocalNuvioBottomNavigationOverlayPadding
import com.nuvio.app.features.addons.*
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.catalog.supportsPagination
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal data class TvCatalog(val addon: ManagedAddon, val catalog: AddonCatalog) {
    val origin = addon.tvOrigin()
    val key = "$origin:${catalog.id}"
    val requiresSearch = catalog.extra.any { it.name == "search" && it.isRequired }
    val genre = catalog.extra.firstOrNull { it.name == "genre" }
}

internal fun tvCatalogs(addons: List<ManagedAddon>, includeSearch: Boolean = false) = addons.filter { it.isActive }.flatMap { addon ->
    addon.manifest!!.catalogs.filter { catalog ->
        catalog.type == "tv" && catalog.extra.none {
            it.isRequired && !(includeSearch && it.name == "search") && (it.name !in listOf("genre", "skip") || it.name == "genre" && it.options.isEmpty())
        }
    }.map { TvCatalog(addon, it) }
}

private data class ChannelPage(
    val channels: List<TvChannel> = emptyList(), val next: Int? = 0,
    val duplicates: Int = 0,
    val loading: Boolean = false, val failed: Boolean = false,
)

@Composable
internal fun TvScreen(open: (MetaPreview) -> Unit, manage: () -> Unit) {
    val auth by AuthRepository.state.collectAsStateWithLifecycle()
    val profiles by ProfileRepository.state.collectAsStateWithLifecycle()
    val owner = remember(auth, profiles.activeProfile) { playbackOwner() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground) {
        key(owner) { TvLists(owner, open, manage) }
    }
}

@Composable
private fun TvLists(owner: String, open: (MetaPreview) -> Unit, manage: () -> Unit) {
    val addons by AddonRepository.uiState.collectAsStateWithLifecycle()
    val ledger by MobileUsage.data.collectAsStateWithLifecycle()
    val profile = ledger.profile(owner)
    val sources = remember(addons) { tvCatalogs(addons.addons, includeSearch = true) }
    val providers = remember(sources) { sources.distinctBy { it.origin } }
    val activeByOrigin = remember(addons) {
        addons.addons.filter { it.isActive }.associateBy { it.tvOrigin() }
    }
    val starKeys = remember(profile.stars) { profile.stars.mapTo(mutableSetOf()) { it.key } }
    val all = stringResource(Res.string.tv_all)
    var origin by rememberSaveable { mutableStateOf("") }
    var catalog by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable(tab) { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    val installed = providers.firstOrNull { it.origin == origin }
    val options = sources.filter { it.origin == installed?.origin }
    val selected = options.firstOrNull { it.key == catalog } ?: options.firstOrNull()
    val requested = selected?.let { listOf(it) } ?: sources
    val needsTerm = requested.any { it.requiresSearch }
    var search by rememberSaveable { mutableStateOf("") }
    val term = if (needsTerm) search.trim() else ""
    val previews = remember(addons) { mutableStateMapOf<String, MetaPreview>() }
    var choices by remember(addons) { mutableStateOf<List<Pair<String, MetaPreview>>>(emptyList()) }
    var noResolver by remember(addons) { mutableStateOf(false) }
    val pages = remember(requested, genre, term) { mutableStateMapOf<String, ChannelPage>() }
    val currentPages = rememberUpdatedState(pages)
    val scope = rememberCoroutineScope()
    val limits = remember { Semaphore(3) }
    val lists = listOf(rememberLazyListState(), rememberLazyListState(), rememberLazyListState())
    val state = lists[tab]
    LaunchedEffect(state) { tvReselect.collect { state.animateScrollToItem(0) } }

    fun category(source: TvCatalog): String? =
        genre.takeIf { source == selected && it in source.genre?.options.orEmpty() }
            ?: source.genre?.takeIf { it.isRequired }?.options?.firstOrNull()

    suspend fun load(source: TvCatalog, refresh: Boolean) {
        if (source.requiresSearch && term.isBlank()) return
        val old = pages[source.key] ?: ChannelPage()
        val next = old.next ?: return
        if (old.loading) return
        pages[source.key] = old.copy(loading = true)
        try {
            val result = limits.withPermit {
                fetchCatalogPage(source.addon.manifest!!.transportUrl, "tv", source.catalog.id,
                    genre = category(source), search = term.takeIf { source.requiresSearch }, skip = next.takeIf { source.catalog.supportsPagination() },
                    forceRefresh = refresh)
            }
            if (owner != playbackOwner()) return
            val rows = result.items.filter { it.type == "tv" && safeTvId(it.id) }.map { preview ->
                val video = preview.defaultVideoId ?: preview.liveVideoIds.singleOrNull()
                val row = TvChannel(source.origin, preview.id, safeLabel(preview.name), safeLabel(source.addon.displayTitle),
                    videoId = video?.takeIf(::safeTvId))
                if (pages === currentPages.value) previews[row.key] = preview
                row
            }
            val merged = (old.channels + rows).distinctBy { it.key }
            val pagination = nextCatalogPaginationState(source.catalog.supportsPagination(), next, result,
                merged.size > old.channels.size, old.duplicates)
            pages[source.key] = ChannelPage(merged, pagination.nextSkip, pagination.consecutiveDuplicatePages)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            pages[source.key] = old.copy(failed = true)
        }
    }

    LaunchedEffect(requested, genre, term) {
        if (term.isNotEmpty()) kotlinx.coroutines.delay(400)
        requested.forEach { launch { load(it, false) } }
    }
    val labels = listOf(stringResource(Res.string.tv_channels), stringResource(Res.string.tv_stars),
        stringResource(Res.string.tv_recent))
    val channels = when (tab) {
        1 -> profile.stars
        2 -> profile.recent
        else -> requested.flatMap { pages[it.key]?.channels.orEmpty() }.distinctBy { it.key }
    }.filter { it.title.contains(query, true) || it.provider.contains(query, true) }
    val bottom = LocalNuvioBottomNavigationOverlayPadding.current
    BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)
            .padding(top = if (maxWidth >= 768.dp) 72.dp else 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.compose_nav_tv), Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall)
                if (tab == 2 && profile.recent.isNotEmpty()) {
                    TextButton(onClick = { clearing = true }) { Text(stringResource(Res.string.tv_clear)) }
                }
            }
            Row(Modifier.fillMaxWidth()) {
                labels.forEachIndexed { index, label ->
                    TextButton(onClick = { tab = index }, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(2.dp),
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (tab == index) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                            contentColor = if (tab == index) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        )) { Text(label) }
                }
            }
            LazyColumn(state = state, contentPadding = PaddingValues(top = 8.dp, bottom = bottom + 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tab == 0 && providers.isNotEmpty()) item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val names = providers.mapIndexed { index, provider ->
                            val label = provider.addon.displayTitle
                            if (providers.count { it.addon.displayTitle == label } > 1) "$label · ${index + 1}" else label
                        }
                        TvMenu(names.getOrNull(installed?.let { providers.indexOf(it) } ?: -1) ?: all, listOf(all) + names) {
                            origin = providers.getOrNull(it - 1)?.origin.orEmpty()
                            catalog = ""
                            genre = ""
                        }
                        if (options.size > 1) TvMenu(selected!!.catalog.name, options.map { it.catalog.name }) {
                            catalog = options[it].key
                            genre = ""
                        }
                        val filter = selected?.genre
                        if (selected != null && filter != null && filter.options.isNotEmpty()) {
                            val choices = if (filter.isRequired) filter.options else listOf(all) + filter.options
                            TvMenu(category(selected) ?: stringResource(Res.string.tv_category), choices) {
                                genre = if (choices[it] == all) "" else choices[it]
                            }
                        }
                    }
                }
                if (tab == 0 && needsTerm) item {
                    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(Res.string.tv_provider_search)) })
                }
                if (channels.isNotEmpty() || query.isNotEmpty()) item {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text(stringResource(Res.string.tv_search)) })
                }
                if (tab == 0 && sources.isEmpty()) item { Text(stringResource(Res.string.tv_setup)) }
                if (tab == 0 && pages.values.any { it.loading }) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (channels.isEmpty() && (tab != 0 || sources.isNotEmpty() && pages.values.none { it.loading })) {
                    item { Text(stringResource(Res.string.tv_empty)) }
                }
                items(channels, key = { it.key }) { channel ->
                    val addon = activeByOrigin[channel.origin]
                    val favorite = channel.key in starKeys
                    val starLabel = stringResource(Res.string.tv_favorite)
                    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 3.dp) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).clickable(enabled = addon != null) {
                                if (owner != playbackOwner()) return@clickable
                                val preview = previews[channel.key]
                                val preferred = preview?.defaultVideoId ?: channel.videoId.takeIf { preview == null }
                                val videos = preferred?.let { listOf(it) } ?: preview?.liveVideoIds.orEmpty().ifEmpty { listOf(channel.id) }
                                val optionsForChannel = videos.filter(::safeTvId).flatMapIndexed { index, video ->
                                    val eligible = activeByOrigin.values.filter { it.manifest?.supportsStream("tv", video) == true }
                                    val local = eligible.filter { it.tvOrigin() == channel.origin }
                                    local.ifEmpty { eligible }.mapIndexed { number, target ->
                                        val label = "${target.displayTitle} · ${number + 1}" + if (videos.size > 1) " / ${index + 1}" else ""
                                        label to MetaPreview(id = channel.id, name = channel.title, type = "tv",
                                            liveOrigin = channel.origin, liveResolver = target.tvOrigin(), defaultVideoId = video)
                                    }
                                }
                                when {
                                    optionsForChannel.isEmpty() -> noResolver = true
                                    optionsForChannel.size == 1 && optionsForChannel.first().second.liveResolver == channel.origin ->
                                        open(optionsForChannel.first().second)
                                    else -> choices = optionsForChannel
                                }
                            }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                ChannelImage(owner, channel, previews[channel.key].takeIf { addon != null })
                                Column(Modifier.padding(start = 12.dp)) {
                                    Text(channel.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(addon?.displayTitle ?: channel.provider + " · " + stringResource(Res.string.tv_unavailable),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            IconToggleButton(checked = favorite, onCheckedChange = { MobileUsage.favorite(owner, channel, it) },
                                modifier = Modifier.size(52.dp).semantics { contentDescription = "$starLabel · ${channel.title}" }) {
                                Text(if (favorite) "★" else "☆", color = if (favorite) Color(0xffffc540) else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 24.sp)
                            }
                        }
                    }
                }
                if (tab == 0) requested.forEach { source ->
                    val page = pages[source.key]
                    if (page?.next != null && !page.loading) item {
                        TextButton(onClick = { scope.launch { load(source, page.failed) } }) {
                            Text(stringResource(if (page.failed) Res.string.tv_retry else Res.string.tv_more) +
                                " · " + source.addon.displayTitle + " · " + source.catalog.name)
                        }
                    }
                }
                item { TextButton(onClick = manage) { Text(stringResource(Res.string.tv_manage)) } }
            }
        }
    }
    if (choices.isNotEmpty() || noResolver) AlertDialog(
        onDismissRequest = { choices = emptyList(); noResolver = false },
        title = { Text(stringResource(if (noResolver) Res.string.tv_unavailable else Res.string.tv_resolver)) },
        text = {
            LazyColumn { items(choices) { (name, preview) ->
                TextButton(onClick = {
                    choices = emptyList()
                    if (owner == playbackOwner()) open(preview)
                }) { Text(name) }
            } }
        },
        confirmButton = { TextButton(onClick = { choices = emptyList(); noResolver = false; manage() }) {
            Text(stringResource(Res.string.tv_manage))
        } },
        dismissButton = { TextButton(onClick = { choices = emptyList(); noResolver = false }) {
            Text(stringResource(Res.string.tv_cancel))
        } },
    )
    if (clearing) AlertDialog(onDismissRequest = { clearing = false },
        title = { Text(stringResource(Res.string.tv_clear_question)) },
        confirmButton = { TextButton(onClick = { MobileUsage.clear(owner, "recent"); clearing = false }) {
            Text(stringResource(Res.string.tv_clear))
        } },
        dismissButton = { TextButton(onClick = { clearing = false }) { Text(stringResource(Res.string.tv_cancel)) } })
}

@Composable
private fun TvMenu(label: String, choices: List<String>, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("$label ▾") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            choices.forEachIndexed { index, choice ->
                DropdownMenuItem(text = { Text(choice) }, onClick = { expanded = false; select(index) })
            }
        }
    }
}

@Composable
private fun ChannelImage(owner: String, row: TvChannel, preview: MetaPreview?) {
    val context = LocalContext.current
    val images = remember(preview) {
        listOfNotNull(preview?.logo, preview?.poster, preview?.banner).distinct().filter {
            it.startsWith("https://") || it.startsWith("http://")
        }
    }
    var index by remember(owner, row.key, images) { mutableIntStateOf(0) }
    val image = images.getOrNull(index)
    Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
        contentAlignment = Alignment.Center) {
        if (image == null) {
            Text(row.title.take(2).uppercase(), color = MaterialTheme.colorScheme.onSecondaryContainer)
        } else {
            val request = remember(context, owner, row.key, image) {
                val cacheKey = "tv-" + opaque("$owner|${row.key}|$image")
                ImageRequest.Builder(context).data(image).memoryCacheKey(cacheKey).diskCacheKey(cacheKey).build()
            }
            AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.size(40.dp), onError = { index++ })
        }
    }
}
