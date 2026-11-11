package one.monero.moneroone.widget

import one.monero.moneroone.data.model.PriceDataPoint
import one.monero.moneroone.ui.screens.chart.TimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The Price widget's saved charts (iOS WidgetPriceCharts / PriceService.widgetCharts tests). */
class WidgetPriceChartsTest {

    private fun series(vararg points: Pair<Long, Double>) =
        WidgetPriceSeries(points.map { it.first }, points.map { it.second })

    @Test fun everyRangeKeepsEverySampleAtItsTimeConvertedAtTheRate() {
        val day = (0 until 288).map { PriceDataPoint(1_000L + it * 300_000L, 100.0 + it) }
        val week = listOf(PriceDataPoint(10L, 90.0), PriceDataPoint(20L, 95.0))
        val charts = WidgetPriceCharts.of(
            mapOf(TimeRange.DAY to day, TimeRange.WEEK to week, TimeRange.ALL to day),
            tip = null, rate = 2.0, currency = "eur"
        )
        assertEquals("eur", charts.currency)
        assertEquals(setOf("1D", "7D"), charts.series.keys)
        assertEquals("No resampling", 288, charts.series.getValue("1D").prices.size)
        assertEquals(day.map { it.timestamp }, charts.series.getValue("1D").times)
        assertEquals(listOf(180.0, 190.0), charts.series.getValue("7D").prices)
    }

    @Test fun theLiveTipEndsEachRangeWhenNewer() {
        val day = listOf(PriceDataPoint(1_000L, 100.0), PriceDataPoint(2_000L, 110.0))
        val charts = WidgetPriceCharts.of(mapOf(TimeRange.DAY to day), PriceDataPoint(3_000L, 120.0), rate = 1.0, currency = "usd")
        assertEquals(listOf(1_000L, 2_000L, 3_000L), charts.series.getValue("1D").times)
    }

    @Test fun aRangeWithFewerThanTwoSamplesIsLeftOut() {
        val charts = WidgetPriceCharts.of(mapOf(TimeRange.DAY to listOf(PriceDataPoint(1L, 1.0))), null, 1.0, "usd")
        assertFalse("1D" in charts.series)
    }

    @Test fun aSaveKeepsTheSavedRangesItLacksInTheSameCurrency() {
        val saved = WidgetPriceCharts("usd", mapOf("1D" to series(1L to 1.0, 2L to 2.0), "1Y" to series(1L to 3.0, 2L to 4.0)))
        val update = WidgetPriceCharts("usd", mapOf("1D" to series(5L to 5.0, 6L to 6.0)))
        val merged = update.keepingRanges(saved)
        assertEquals(series(5L to 5.0, 6L to 6.0), merged.series["1D"])
        assertEquals(series(1L to 3.0, 2L to 4.0), merged.series["1Y"])
    }

    @Test fun aSaveInAnotherCurrencyDropsTheSavedRanges() {
        val saved = WidgetPriceCharts("usd", mapOf("1Y" to series(1L to 3.0, 2L to 4.0)))
        val update = WidgetPriceCharts("eur", mapOf("1D" to series(5L to 5.0, 6L to 6.0)))
        assertEquals(setOf("1D"), update.keepingRanges(saved).series.keys)
        assertSame(update, update.keepingRanges(null))
    }

    @Test fun theSavedPriceIsTheTipOnlyWhenNewer() {
        val s = series(1_000L to 100.0, 2_000L to 110.0)
        assertEquals(series(1_000L to 100.0, 2_000L to 110.0, 3_000L to 120.0), s.withTip(3_000L, 120.0))
        assertSame(s, s.withTip(2_000L, 120.0))
        assertSame(s, s.withTip(null, 120.0))
        assertSame(s, s.withTip(3_000L, null))
        assertSame(s, s.withTip(3_000L, 0.0))
        assertSame(s, s.withTip(3_000L, Double.NaN))
    }

    @Test fun onlyTheWidgetRangesMapToATimeRange() {
        assertEquals(TimeRange.DAY, WidgetPriceCharts.timeRange("1D"))
        assertEquals(TimeRange.YEAR, WidgetPriceCharts.timeRange("1Y"))
        assertNull(WidgetPriceCharts.timeRange("All"))
    }
}
