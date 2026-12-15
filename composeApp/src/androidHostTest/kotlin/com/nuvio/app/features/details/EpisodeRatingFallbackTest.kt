package com.nuvio.app.features.details

import android.app.Application
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeRatingFallbackTest {
    @Test
    fun matchedEpisodeKeepsItsProvenanceAcrossAnimeNumbering() {
        val original = ExternalEpisodeRating(2, 1, "2026-01-01", 8.1, "tt42", "SeriesGraph", "100")
        val other = original.copy(episode = 2, episodeId = "tt43", rating = 6.4)
        val requested = AddonEpisodeAirDate(1, 13, "2026-01-01", imdbSeason = 2, imdbEpisode = 1)
        val result = alignRequestedRatings(listOf(requested), listOf(other, original))
        assertEquals(original, result[1 to 13])
        val byId = requested.copy(episodeId = "tt43")
        assertEquals(other, alignRequestedRatings(listOf(byId), listOf(original, other))[1 to 13])
        assertTrue(alignRequestedRatings(listOf(byId), listOf(original)).isEmpty())
        assertTrue(alignRequestedRatings(listOf(requested), listOf(original, original)).isEmpty())
    }

    @Test
    fun ambiguousDatesAndSpecialsNeverFillARegularCard() {
        val card = AddonEpisodeAirDate(1, 1, "2026-01-01")
        val row = ExternalEpisodeRating(2, 1, card.released, 8.1)
        assertTrue(alignRequestedRatings(listOf(card), listOf(row, row.copy(episode = 2))).isEmpty())
        assertTrue(alignRequestedRatings(listOf(card), listOf(row.copy(season = 0))).isEmpty())
        assertTrue(alignRequestedRatings(listOf(card, card.copy(episode = 2)), listOf(row)).isEmpty())
    }

    @Test
    fun fullBuildHasPublicEpisodeProviders() {
        assertTrue(ImdbEpisodeRatingsConfig.IMDB_RATINGS_API_BASE_URL.startsWith("https://"))
        assertTrue(ImdbEpisodeRatingsConfig.IMDB_TAPFRAME_API_BASE_URL.startsWith("https://"))
    }

    @Test
    fun partialSeasonIsCompletedOnceWithoutReplacingTheFirstRating() = runBlocking {
        val repo = ImdbEpisodeRatingsRepository
        val first = SeriesGraphEpisodeRatingDto(1, 1, 7.7, tconst = "tt8631904")
        val second = SeriesGraphEpisodeRatingDto(1, 2, 7.1, tconst = "tt8631908")
        val requested = (1..2).map { AddonEpisodeAirDate(1, it, null) }
        mockkObject(ImdbTapframeApi, SeriesGraphApi)
        try {
            repo.clearCache()
            coEvery { ImdbTapframeApi.getSeasonRatings("tt2934286") } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(first)))
            coEvery { SeriesGraphApi.getSeasonRatings(52814) } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(first.copy(voteAverage = 6.0), second)))
            repeat(2) {
                val actual = repo.getEpisodeRatings("tt2934286", 52814, requested)
                assertEquals(7.7, actual[1 to 1]?.rating)
                assertEquals("Tapframe", actual[1 to 1]?.provider)
                assertEquals("tt8631904", actual[1 to 1]?.episodeId)
                assertEquals(7.1, actual[1 to 2]?.rating)
                assertEquals("SeriesGraph", actual[1 to 2]?.provider)
                assertEquals("52814", actual[1 to 2]?.seriesId)
            }
            coVerify(exactly = 1) { ImdbTapframeApi.getSeasonRatings("tt2934286") }
            coVerify(exactly = 1) { SeriesGraphApi.getSeasonRatings(52814) }
            repo.clearCache()
            coEvery { ImdbTapframeApi.getSeasonRatings("tt2934286") } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(second, first)))
            assertEquals(7.1, repo.getEpisodeRatings("tt2934286", 52814, requested)[1 to 2]?.rating)
            coVerify(exactly = 1) { SeriesGraphApi.getSeasonRatings(52814) }
            repo.clearCache()
            coEvery { ImdbTapframeApi.getSeasonRatings("tt2934286") } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(first)))
            coEvery { SeriesGraphApi.getSeasonRatings(52814) } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(second.copy(seasonNumber = 2))))
            assertEquals(7.7, repo.getEpisodeRatings("tt2934286", 52814, requested).values.single().rating)
        } finally {
            repo.clearCache()
            unmockkObject(ImdbTapframeApi, SeriesGraphApi)
        }
    }

    @Test
    fun unavailablePrimaryCoalescesOneFallbackAndReusesItUntilCleared() = runBlocking {
        val repository = ImdbEpisodeRatingsRepository
        repository.clearCache()
        mockkObject(ImdbTapframeApi, SeriesGraphApi)
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        try {
            coEvery { ImdbTapframeApi.getSeasonRatings("tt123") } coAnswers {
                started.complete(Unit)
                resume.await()
                emptyList()
            }
            val season = SeriesGraphSeasonRatingsDto(listOf(SeriesGraphEpisodeRatingDto(2, 4, 8.5)))
            coEvery { SeriesGraphApi.getSeasonRatings(456) } returns listOf(season)
            withTimeout(10_000L) {
                val first = async { repository.getEpisodeRatings("tt123:2:4", 456, emptyList()) }
                started.await()
                val second = async { repository.getEpisodeRatings("tt123", 456, emptyList()) }
                kotlinx.coroutines.yield()
                resume.complete(Unit)
                assertEquals(8.5, first.await()[2 to 4]?.rating)
                assertEquals(first.await(), second.await())
                assertEquals(first.await(), repository.getEpisodeRatings("tt123", 456, emptyList()))
                coVerify(exactly = 1) { ImdbTapframeApi.getSeasonRatings("tt123") }
                coVerify(exactly = 1) { SeriesGraphApi.getSeasonRatings(456) }
                repository.clearCache()
                coEvery { SeriesGraphApi.getSeasonRatings(456) } returns emptyList()
                assertTrue(repository.getEpisodeRatings("tt123", 456, emptyList()).isEmpty())
            }
        } finally {
            resume.complete(Unit)
            repository.clearCache()
            unmockkObject(ImdbTapframeApi, SeriesGraphApi)
        }
    }
}
