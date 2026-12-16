package com.nuvio.app

import com.nuvio.app.features.details.parseImdbSeasons
import com.nuvio.app.features.addons.*
import kotlin.test.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class Beta12Test {
    private val day = "2026-12-15"
    private val mb = 1_000_000L
    private fun item(id: Int, session: String = "$id") = Visit(session, "$id", "Title $id", "Source", "Filmes", 1)
    private fun volumes(vararg days: Pair<String, Int>) = days.associate { it.first to Volume(it.second * mb) }

    @Test fun p2pReplayedBatchesDoNotInflateTotals() {
        val counter = PayloadCounter()
        val profile = ProfileUsage()
        assertTrue(profile.history.isEmpty())
        val bytes = Volume(counter.accept("a", 1080 * mb, true), 120 * mb)
        val watched = profile.confirm(item(1), null).add(item(1), day, bytes, 1000)
        assertEquals(1200 * mb, watched.history.single().volume.total)
        assertEquals("1,20 GB", formatBytes(bytes.total))
        assertEquals(0L, counter.accept("a", 1080 * mb, true))
        assertEquals(0L, counter.accept("a", 500 * mb, true))
        assertEquals(0L, counter.accept("a", 1200 * mb, false))
        assertEquals(0L, counter.accept("a", 1220 * mb, true))
        assertEquals(20 * mb, counter.accept("a", 1240 * mb, true))
        val failure = watched.copy(pending = volumes(day to 42))
        assertEquals(1200 * mb, failure.days.getValue(day).getValue("Filmes").total)
        assertEquals(1, failure.history.size)
    }

    @Test fun networkTransitionsAndLateBytes() {
        val live = item(1).copy(kind = "Canais")
        val episode = item(2).copy(kind = "Episódios")
        val bytes = Volume(120 * mb).onNetwork(1) + Volume(40 * mb).onNetwork(0) + Volume(80 * mb).onNetwork(2)
        assertEquals(240 * mb, bytes.total)
        assertEquals(40 * mb, bytes.unknown)
        val profile = ProfileUsage().confirm(live, null).add(live, day, bytes, 1000)
            .add(live, day, Volume(0, 0) + Volume(30 * mb) + Volume(20 * mb), 500)
        assertEquals(290 * mb, profile.history.single().volume.total)
        val result = profile.confirm(episode, null).add(episode, day, Volume(15 * mb), 500)
            .add(live, day, Volume(2 * mb), 0)
        assertEquals(listOf(15 * mb, 292 * mb), result.history.map { it.volume.total })
    }

    @Test fun historyAndTotalsRemainIndependent() {
        var state = UsageLedger()
        for (i in 1..11) state = state.update("a") { it.confirm(item(i), null).add(item(i), day, Volume(1000 * mb), 0) }
        val first = state.profile("a")
        assertEquals(10, first.history.size)
        assertEquals(11000 * mb, first.days.getValue(day).getValue("Filmes").total)
        val repeat = item(2, "new")
        val after = state.update("a") { it.confirm(repeat, null).add(repeat, day, Volume(250 * mb), 0) }
        assertEquals(250 * mb, after.profile("a").history.first().volume.total)
        assertEquals(11250 * mb, after.profile("a").days.getValue(day).getValue("Filmes").total)
        assertEquals(ProfileUsage(), after.profile("b"))
        val late = after.profile("a").add(item(2), day, Volume(100), 0)
        assertEquals(250 * mb, late.history.first().volume.total)
    }

    @Test fun engineConfirmationRequiresProgressAcrossSamples() {
        val clock = PlaybackClock()
        val start = com.nuvio.app.features.player.PlayerPlaybackSnapshot(
            isPlaying = true, isLoading = false, renderedFrames = 1, renderedAudio = 1)
        val second = start.copy(positionMs = 1000, renderedFrames = 25, renderedAudio = 45)
        assertEquals(0L, clock.advance(start, 1, 0))
        assertEquals(0L, clock.advance(second.copy(isLoading = true), 1, 1000))
        assertEquals(0L, clock.advance(start, 2, 1500))
        assertEquals(1000L, clock.advance(second, 2, 2500))
        assertEquals(0L, clock.advance(second.copy(positionMs = 1100), 2, 2600))
        assertEquals(0L, clock.advance(second.copy(positionMs = 90000, renderedFrames = 80, renderedAudio = 81), 2, 2700))
        val mpv = start.copy(renderedFrames = -1, renderedAudio = -1, estimatedFrame = 2, audioPtsMs = 50)
        assertEquals(0L, clock.advance(mpv, 3, 3000))
        assertEquals(0L, clock.advance(mpv.copy(estimatedFrame = 8, positionMs = 400), 3, 3400))
        assertEquals(500L, clock.advance(mpv.copy(estimatedFrame = 20, positionMs = 900, audioPtsMs = 890), 3, 3900))
    }

    @Test fun countersRequireContinuity() {
        val start = Reading(1, 200, 1, 1, day, 100, 100, 1, "UTC")
        val end = start.copy(rx = 11000000100, tx = 148)
        assertEquals(11000000000, end.delta(start).rx)
        assertEquals(48L, end.delta(start).tx)
        assertNull(end.copy(boot = 2).delta(start).rx)
        assertTrue(end.copy(rx = -1).delta(start).gap)
        assertNull(start.delta(end).rx)
        assertEquals(0L, end.delta(end).total)
        assertTrue(end.delta(end).known)
        assertFalse(end.copy(boot = -1).delta(start).known)
    }

    @Test fun civilCalendarBoundaries() {
        val sample = volumes("2025-12-15" to 99, "2025-12-16" to 100, "2026-01-01" to 200,
            "2026-12-13" to 300, "2026-12-14" to 400, day to 500, "2026-12-16" to 999)
        assertEquals(listOf(900 * mb, 1500 * mb, 1400 * mb),
            (0..2).map { sample.sumPeriod(periodStart(day, it), day).total })
        val jan = "2027-01-01"
        val dec = "2026-12-31"
        val winter = volumes(dec to 600, jan to 250)
        assertEquals(850 * mb, winter.sumPeriod(periodStart(jan, 0), jan).total)
        assertEquals(250 * mb, winter.sumPeriod(periodStart(jan, 2), jan).total)
        assertEquals("2027-03-01", periodStart("2028-02-29", 1))
        val monday = "2026-12-14"
        assertEquals(80 * mb, volumes("2026-12-13" to 175, monday to 80).sumPeriod(periodStart(monday, 0), monday).total)
        val session = ProfileUsage().confirm(item(1), null).add(item(1), dec, Volume(20 * mb), 1)
            .add(item(1), jan, Volume(30 * mb), 2)
        assertEquals(50 * mb, session.history.single().volume.total)
        assertEquals(30 * mb, session.days.getValue(jan).getValue("Filmes").total)
    }

    @Test fun channelListsSurviveRestartAndAreIndependentOfProfileHistory() {
        fun channel(letter: Char) = TvChannel("provider${letter.code % 2}", "$letter", "$letter", "TV")
        val favorite = channel('E')
        var profile = ProfileUsage().star(favorite, true).star(favorite, true)
        assertTrue(profile.recent.isEmpty())
        assertTrue(profile.history.isEmpty())
        for (letter in "ABCDEFGHIJKLE") {
            val row = channel(letter)
            profile = profile.confirm(item(letter.code), row)
        }
        assertEquals("ELKJIHGFDC", profile.recent.joinToString("") { it.title })
        assertNotEquals(favorite.key, favorite.copy(origin = "other").key)
        val cleared = profile.copy(recent = emptyList())
        assertEquals(listOf(favorite), cleared.stars)
        assertEquals(10, cleared.history.size)
        assertEquals(cleared, Json.decodeFromString<ProfileUsage>(Json.encodeToString(cleared)))
        assertFalse(safeTvId("https://private.invalid/token"))
    }

    @Test fun twoInstallationsWithSearchOnlyAndBrowsableCatalogs() {
        val manifest = """{"id":"sample","name":"Test","version":"1.0","types":["tv"],
            "resources":["catalog","stream"],"catalogs":[
            {"id":"local","type":"tv","extra":[{"name":"genre","isRequired":true,"options":["Esportes"]},{"name":"skip"}]},
            {"id":"search","type":"tv","extra":[{"name":"search","isRequired":true}]},
            {"id":"film","type":"movie"}]}"""
        fun installed(path: String): ManagedAddon {
            val url = "https://example.invalid/$path/manifest.json"
            return ManagedAddon(url, AddonManifestParser.parse(url, manifest))
        }
        val first = installed("a")
        val second = installed("b")
        val sources = tvCatalogs(listOf(first, second, installed("c").copy(enabled = false)))
        assertEquals(2, sources.size)
        assertEquals(listOf("Esportes"), sources.first().genre?.options)
        assertNotEquals(sources.first().origin, sources.last().origin)
        assertEquals(first.tvOrigin(), first.copy(userSetName = "Renamed").tvOrigin())
        assertTrue(tvCatalogs(emptyList()).isEmpty())
    }

    @Test fun ratingsExcludeCommunityAndInvalidVotes() {
        val input = """[{"episodes":[{"vote_average":8,"community_avg":7},
            {"imdb_rating":0},{"imdb_rating":11},{"imdb_rating":"NaN"},{"imdb_rating":4,"imdb_votes":0},
            {"imdb_rating":"7.7","community_avg":6,"imdb_votes":8,"tconst":"tt8631904"}]}]"""
        val row = parseImdbSeasons(input).single().episodes!!.single()
        assertEquals(7.7, row.voteAverage)
        assertEquals("tt8631904", row.tconst)
    }
}
