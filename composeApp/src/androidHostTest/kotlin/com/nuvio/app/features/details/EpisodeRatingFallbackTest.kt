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
                assertEquals(mapOf((1 to 1) to 7.7, (1 to 2) to 7.1),
                    repo.getEpisodeRatings("tt2934286", 52814, requested))
            }
            coVerify(exactly = 1) { ImdbTapframeApi.getSeasonRatings("tt2934286") }
            coVerify(exactly = 1) { SeriesGraphApi.getSeasonRatings(52814) }
            repo.clearCache()
            coEvery { ImdbTapframeApi.getSeasonRatings("tt2934286") } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(second, first)))
            assertEquals(7.1, repo.getEpisodeRatings("tt2934286", 52814, requested)[1 to 2])
            coVerify(exactly = 1) { SeriesGraphApi.getSeasonRatings(52814) }
            repo.clearCache()
            coEvery { ImdbTapframeApi.getSeasonRatings("tt2934286") } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(first)))
            coEvery { SeriesGraphApi.getSeasonRatings(52814) } returns
                listOf(SeriesGraphSeasonRatingsDto(listOf(second.copy(seasonNumber = 2))))
            assertEquals(mapOf((1 to 1) to 7.7), repo.getEpisodeRatings("tt2934286", 52814, requested))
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
                assertEquals(mapOf((2 to 4) to 8.5), first.await())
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
