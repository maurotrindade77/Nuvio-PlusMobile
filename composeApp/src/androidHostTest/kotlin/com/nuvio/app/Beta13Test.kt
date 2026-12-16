package com.nuvio.app

import com.nuvio.app.features.details.*
import kotlinx.serialization.json.Json
import kotlin.test.*

class Beta13Test {
    @Test fun aRatingCannotBeUsedTwiceEvenWithConflictingDates() {
        val first = AddonEpisodeAirDate(1, 1, "2026-01-01")
        val second = first.copy(episode = 2, released = "2026-01-02")
        val row = ExternalEpisodeRating(1, 1, second.released, 7.7)
        for (cards in listOf(listOf(first, second), listOf(second, first))) {
            assertEquals(mapOf((1 to 1) to row), alignRequestedRatings(cards, listOf(row)))
        }
    }

    @Test fun ambiguousCardNumberCannotDistributeOneBadgeToTwoVideos() {
        val a = AddonEpisodeAirDate(1, 1, null, "tt1")
        val b = a.copy(episodeId = "tt2")
        val row = ExternalEpisodeRating(1, 1, null, 8.5, "tt1")
        assertTrue(alignRequestedRatings(listOf(a,b), listOf(row)).isEmpty())
    }

    @Test fun damagedSeasonAndNullRowPreserveValidEpisodes() {
        val seasons = parseImdbSeasons("""[{},{"episodes":null},{"episodes":[false,null,
           {"season_number":1,"episode_number":1,"imdb_rating":"7.7","imdb_votes":10},
           {"season_number":1,"episode_number":2,"imdb_rating":7.1,"imdb_votes":0}]}]""")
        assertEquals(7.7, seasons.flatMap { it.episodes.orEmpty() }.single().voteAverage)
        assertFails { parseImdbSeasons("[{") }
    }

    @Test fun oldConfirmationCannotReorderOrReplaceRewatchedContent() {
        val late = Visit("one","A","old","x","Canais",1)
        val current = late.copy(session = "new", started = 3)
        val channel = TvChannel("x","A","A","x",3)
        val profile = ProfileUsage().confirm(current,channel).confirm(late,channel.copy(time=1))
        assertEquals(current, profile.history.single())
        assertEquals(channel, profile.recent.single())
    }

    @Test fun mobilePeriodsAndLegacyLedger() {
        assertEquals(listOf("2026-12-14","2025-12-17","2026-01-01"), (0..2).map { periodStart("2026-12-16",it) })
        val old = Json.decodeFromString<UsageLedger>("""{"profiles":{"a":{"stars":[{"origin":"o","id":"id","title":"X","provider":"tv"}],"days":{"2026-12-16":{"Canais":{"rx":9999999999}}}}}}""")
        assertEquals("X",old.profile("a").stars.single().title)
        assertEquals(9999999999L,old.profile("a").days.values.single().values.single().total)
        assertEquals(ProfileUsage(),old.profile("b"))
    }

    @Test fun uncertainIntervalIsNotFullyChargedToTheLastDay() {
        val a = Reading(1,1,100,90,"2026-12-31",100,200,1,"UTC")
        val b = a.copy(time=200,uptime=190,day="2027-01-01",rx=300)
        val ledger = UsageLedger().sample(a).sample(b)
        assertEquals(0L,ledger.app.sumPeriod(b.day,b.day).total)
    }

    @Test fun channelAndVideoAreSeparateAndDuplicatePagesAdvance() {
        val parsed = com.nuvio.app.features.home.HomeCatalogParser.parseCatalogResponse(
            """{"metas":[null,{"type":"tv","name":"Studio","id":"X","logo":"https://example.invalid/art","behaviorHints":{"defaultVideoId":"Y"}}]}""")
        val item = parsed.items.single()
        assertEquals("X",item.id)
        assertEquals("Y",item.defaultVideoId)
        assertEquals("https://example.invalid/art",item.logo)
        assertEquals(2,parsed.rawItemCount)
        val seen = mutableSetOf<String>()
        var skip: Int? = 0
        var duplicates = 0
        for (ids in listOf("AB","AB","C","")) {
            val page = com.nuvio.app.features.catalog.CatalogPage(ids.map { item.copy(id=it.toString()) },
                ids.length, requireNotNull(skip)+ids.length)
            val next = com.nuvio.app.features.catalog.nextCatalogPaginationState(true,requireNotNull(skip),page,
                seen.addAll(page.items.map { it.id }), duplicates)
            duplicates = next.consecutiveDuplicatePages
            skip = next.nextSkip
        }
        assertNull(skip)
        assertEquals(setOf("A","B","C"),seen)
    }

    @Test fun restartDoesNotReplayACommittedSnapshot() {
        val before = UsageLedger(sequence=12,openOwners=setOf("a"),
            profiles=mapOf("a" to ProfileUsage(pending=mapOf("2026-01-01" to Volume(42)))))
        val after = Json.decodeFromString<UsageLedger>(Json.encodeToString(UsageLedger.serializer(),before)).recovered()
        assertEquals(after,after.recovered())
        assertTrue(after.profile("a").interrupted)
        assertEquals(42L,after.profile("a").pending.values.single().total)
        assertFalse(after.profile("b").interrupted)
    }

    @Test fun highWaterMarksQuarantineSharedIntervals() {
        val c = PayloadCounter()
        assertEquals(100L,c.accept("first",100,true))
        assertEquals(0L,c.accept("first",170,false))
        assertEquals(0L,c.accept("first",180,true))
        assertEquals(10L,c.accept("first",190,true))
        assertEquals(0L,c.accept("first",155,true))
        assertEquals(55L,c.accept("second",55,true))
    }

    @Test fun twentyOneVisitsKeepLateBytesOffTheNewSelection() {
        val item = Visit("1","A","A","Test","Filmes",1)
        var state = ProfileUsage().confirm(item,null)
        for (n in 2..21) state = state.confirm(item.copy(session="$n",key="$n",started=n.toLong()),null)
        state = state.add(item, "2026-12-16",Volume(80),0)
        assertEquals(10,state.history.size)
        assertEquals("21",state.history.first().session)
        assertTrue(state.history.none { it.volume.known })
        assertEquals(80L,state.days.values.single().values.single().total)
    }
}
