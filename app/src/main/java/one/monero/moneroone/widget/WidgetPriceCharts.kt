package one.monero.moneroone.widget

import kotlinx.serialization.Serializable
import one.monero.moneroone.data.model.PriceDataPoint
import one.monero.moneroone.data.util.ChartMath
import one.monero.moneroone.ui.screens.chart.TimeRange

/**
 * The price chart samples of one range, as the app's chart draws them: every real sample,
 * then the live price, in the selected currency. `times[i]` (ms) is when `prices[i]` was
 * sampled (iOS WidgetPriceSeries).
 */
@Serializable
data class WidgetPriceSeries(val times: List<Long>, val prices: List<Double>) {

    /**
     * The series with a newer live price as its last point, as the app's chart adds its live
     * tip. The saved samples are never altered. The series stays as it is when the price is
     * not newer than its last point.
     */
    fun withTip(timeMs: Long?, price: Double?): WidgetPriceSeries {
        if (timeMs == null || price == null || !price.isFinite() || price <= 0) return this
        val last = times.lastOrNull() ?: return this
        if (times.size != prices.size || timeMs <= last) return this
        return WidgetPriceSeries(times + timeMs, prices + price)
    }
}

/**
 * The price chart of each range the Price widgets offer, saved by the app whenever it loads
 * a range or the price. The widget never fetches a chart, so a range tap needs no network
 * (iOS WidgetPriceCharts).
 */
@Serializable
data class WidgetPriceCharts(val currency: String, val series: Map<String, WidgetPriceSeries>) {

    /**
     * These charts, plus each range of [saved] that these lack, when both are in the same
     * currency. A save never replaces a saved range with nothing: a background price check
     * loads only one range. Saved charts in another currency are dropped.
     */
    fun keepingRanges(saved: WidgetPriceCharts?): WidgetPriceCharts {
        if (saved == null || saved.currency != currency) return this
        val merged = series.toMutableMap()
        for ((range, old) in saved.series) {
            if (range !in merged && range in RANGES) merged[range] = old
        }
        return WidgetPriceCharts(currency, merged)
    }

    companion object {
        /** Range keys in row order, as the chart cache uses them (TimeRange.apiRange). */
        val RANGES = listOf("1D", "7D", "1M", "1Y")

        /** The range of a key; null for a key the widgets do not offer. */
        fun timeRange(key: String): TimeRange? =
            TimeRange.entries.firstOrNull { it.apiRange == key && key in RANGES }

        /**
         * Each widget range as the app draws it (every cached sample in USD, then the live
         * tip), converted at [rate]. No resampling: the widget plots these samples at their
         * own times. A range with fewer than two samples is left out.
         */
        fun of(cache: Map<TimeRange, List<PriceDataPoint>>, tip: PriceDataPoint?, rate: Double, currency: String): WidgetPriceCharts {
            val series = LinkedHashMap<String, WidgetPriceSeries>()
            for (key in RANGES) {
                val range = timeRange(key) ?: continue
                val points = ChartMath.chartSeries(cache[range].orEmpty(), tip)
                if (points.size < 2) continue
                series[key] = WidgetPriceSeries(points.map { it.timestamp }, points.map { it.price * rate })
            }
            return WidgetPriceCharts(currency, series)
        }
    }
}
