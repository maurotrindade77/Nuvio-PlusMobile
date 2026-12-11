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
