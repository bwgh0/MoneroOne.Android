package one.monero.moneroone.data.util

import one.monero.moneroone.data.model.CMCPoint
import one.monero.moneroone.data.model.PriceDataPoint
import one.monero.moneroone.ui.screens.chart.TimeRange
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * The price chart's data rules, shared with iOS (PriceService). Charts draw
 * every real sample with straight segments: no smoothing, no downsampling.
 */
object ChartMath {

    /**
     * Every usable sample of an API response, oldest first: one per
     * timestamp (the last one wins), none older than [range] keeps, no
     * garbage, and no isolated spikes.
     */
    fun chartSamples(points: List<CMCPoint>, range: TimeRange, nowMs: Long): List<PriceDataPoint> {
        val byTime = HashMap<Long, Double>(points.size)
        for (point in points) {
            val seconds = point.s?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
            val price = point.v?.firstOrNull()?.takeIf { it.isFinite() && it > 0 } ?: continue
            byTime[(seconds * 1000).roundToLong()] = price
        }
        val cutoff = range.spanMs?.let { nowMs - it }
        val samples = byTime.entries
            .filter { cutoff == null || it.key >= cutoff }
            .sortedBy { it.key }
            .map { PriceDataPoint(it.key, it.value) }
        return removingIsolatedSpikes(samples)
    }

    /**
     * Drops a sample that is [factor] times off both of its neighbors, a
     * bad print that no market moved to and back. A real move stays,
     * because its next sample is near it.
     */
    fun removingIsolatedSpikes(samples: List<PriceDataPoint>, factor: Double = 5.0): List<PriceDataPoint> {
        if (samples.size < 3) return samples
        val kept = ArrayList<PriceDataPoint>(samples.size)
        for ((i, sample) in samples.withIndex()) {
            if (i > 0 && i < samples.lastIndex) {
                val previous = samples[i - 1].price
                val next = samples[i + 1].price
                val farFromPrevious = sample.price > previous * factor || sample.price < previous / factor
                val farFromNext = sample.price > next * factor || sample.price < next / factor
                if (farFromPrevious && farFromNext) continue
            }
            kept.add(sample)
        }
        return kept
    }

    /**
     * The drawn series: the samples, then the live price as the last point
     * when it is newer than the last sample. Built on every read and never
     * cached, so the line always ends at the price in the header.
     */
    fun chartSeries(samples: List<PriceDataPoint>, tip: PriceDataPoint?): List<PriceDataPoint> {
        val last = samples.lastOrNull() ?: return samples
        if (tip == null || tip.timestamp <= last.timestamp) return samples
        return samples + tip
    }

    /** The Y range for [values]: 5% of the span above and below; a band for a flat line. */
    fun chartYDomain(values: List<Double>): ClosedFloatingPointRange<Double> {
        val finite = values.filter { it.isFinite() }
        val low = finite.minOrNull() ?: return 0.0..100.0
        val high = finite.maxOrNull() ?: return 0.0..100.0
        if (high > low) {
            val padding = (high - low) * 0.05
            return (low - padding)..(high + padding)
        }
        val padding = max(abs(low) * 0.05, 1.0)
        return (low - padding)..(high + padding)
    }

    /** Percent change from the first point to the last; null for fewer than two or a start at zero. */
    inline fun <T> percentChange(points: List<T>, value: (T) -> Double): Double? {
        if (points.size < 2) return null
        val first = value(points.first())
        if (!(first > 0)) return null
        return (value(points.last()) - first) / first * 100
    }
}
