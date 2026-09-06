package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure-math percentile checks for [LatencyStats] against a known sample set. */
class LatencyStatsTest {

    // 1..100 ms, in ascending order already — the simplest set where the
    // nearest-rank percentile has an obvious, hand-checkable answer.
    private val oneToHundred = (1L..100L).toList()

    @Test
    fun percentile_oneToHundred_matchesNearestRank() {
        assertEquals(50L, LatencyStats.percentile(oneToHundred, 50.0))
        assertEquals(90L, LatencyStats.percentile(oneToHundred, 90.0))
        assertEquals(95L, LatencyStats.percentile(oneToHundred, 95.0))
        assertEquals(100L, LatencyStats.percentile(oneToHundred, 100.0))
    }

    @Test
    fun percentile_isOrderIndependent() {
        val shuffled = oneToHundred.shuffled(java.util.Random(42))
        assertEquals(50L, LatencyStats.percentile(shuffled, 50.0))
        assertEquals(95L, LatencyStats.percentile(shuffled, 95.0))
    }

    @Test
    fun percentile_smallEvenSet() {
        // p50 of {1,2,3,4} is the ceil(0.5*4)=2nd smallest -> 2.
        val s = listOf(1L, 2L, 3L, 4L)
        assertEquals(2L, LatencyStats.percentile(s, 50.0))
        assertEquals(4L, LatencyStats.percentile(s, 90.0))
        assertEquals(4L, LatencyStats.percentile(s, 95.0))
    }

    @Test
    fun percentile_singleSample() {
        assertEquals(7L, LatencyStats.percentile(listOf(7L), 50.0))
        assertEquals(7L, LatencyStats.percentile(listOf(7L), 99.0))
    }

    @Test
    fun percentile_emptyIsZero() {
        assertEquals(0L, LatencyStats.percentile(emptyList(), 50.0))
    }

    @Test
    fun summarize_oneToHundred_reportsCountAndMax() {
        val stats = LatencyStats.summarize(oneToHundred)
        assertEquals(100, stats.count)
        assertEquals(50L, stats.p50)
        assertEquals(90L, stats.p90)
        assertEquals(95L, stats.p95)
        assertEquals(100L, stats.max)
    }

    @Test
    fun summarize_empty_isAllZero() {
        val stats = LatencyStats.summarize(emptyList())
        assertEquals(0, stats.count)
        assertEquals(0L, stats.p50)
        assertEquals(0L, stats.p90)
        assertEquals(0L, stats.p95)
        assertEquals(0L, stats.max)
    }

    @Test
    fun toJson_carriesAllFiveFields() {
        val json = LatencyStats.summarize(oneToHundred).toJson()
        assertEquals(100, json.getInt("count"))
        assertEquals(50L, json.getLong("p50"))
        assertEquals(90L, json.getLong("p90"))
        assertEquals(95L, json.getLong("p95"))
        assertEquals(100L, json.getLong("max"))
    }
}
