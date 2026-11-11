package one.monero.moneroone.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.format.DateFormat
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import one.monero.moneroone.MainActivity
import one.monero.moneroone.R
import one.monero.moneroone.core.locale.tr
import one.monero.moneroone.data.util.ChartMath
import one.monero.moneroone.ui.screens.chart.ChartDateFormats
import one.monero.moneroone.ui.screens.chart.ChartTimeAxis
import java.text.NumberFormat
import java.util.Locale
import java.util.TimeZone

class PriceWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            updateWidget(context, appWidgetManager, id)
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle?) {
        updateWidget(context, appWidgetManager, appWidgetId)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        PriceUpdateWorker.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        PriceUpdateWorker.cancel(context)
    }

    companion object {
        /** Brand orange for the current night mode (values or values-night monero_orange). */
        private fun orange(context: Context) = context.getColor(R.color.monero_orange)
        private const val X_LABEL_INSET = 4f
        private const val X_LABEL_GAP = 8f

        private enum class Size { SMALL, MEDIUM, LARGE }

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, PriceWidgetReceiver::class.java))
            for (id in ids) {
                updateWidget(context, manager, id)
            }
        }

        /** A range button's view, in row order (WidgetPriceCharts.RANGES). */
        private val RANGE_VIEWS = listOf(R.id.range_1d, R.id.range_7d, R.id.range_1m, R.id.range_1y)
        private val RANGE_TITLES = listOf("24H", "1W", "1M", "1Y")
        const val ACTION_SELECT_RANGE = "one.monero.moneroone.widget.SELECT_PRICE_RANGE"
        const val EXTRA_RANGE = "range"

        /** A range tap: every Price widget charts that range from the saved samples, with no network. */
        fun selectRange(context: Context, range: String) {
            WidgetDataStore.setPriceRange(context, range)
            updateAll(context)
        }

        /**
         * What the widget shows. The chart is the saved range's samples in the price's
         * currency; samples saved in another currency are left out until the app saves again.
         */
        private class Snapshot(
            val price: Float,
            /** The API's 24h change, for the small widget. */
            val change: Float,
            val symbol: String,
            /** The range the medium and large widgets chart ("1D", "7D", "1M", "1Y"). */
            val range: String,
            /** That range's samples with the saved price as the tip; null until the app saved the range. */
            val series: WidgetPriceSeries?,
            val updatedAt: Long
        ) {
            /** Every sample at its own time; null below two samples. */
            val chart: WidgetPriceSeries?
                get() = series?.takeIf { it.prices.size >= 2 && it.times.size == it.prices.size }

            /** The change across the charted range, first sample to the live tip (iOS rangeChange). */
            val rangeChange: Double?
                get() = chart?.let { ChartMath.percentChange(it.prices) { p -> p } }
        }

        private fun load(context: Context): Snapshot {
            val price = WidgetDataStore.getPrice(context)
            val updatedAt = WidgetDataStore.getPriceUpdatedAt(context)
            val range = WidgetDataStore.getPriceRange(context)
            val charts = WidgetDataStore.loadPriceCharts(context)
            val series = charts?.takeIf { it.currency == WidgetDataStore.getCurrencyCode(context) }
                ?.series?.get(range)
                ?.withTip(updatedAt.takeIf { it > 0 }, price.toDouble().takeIf { it > 0 })
            return Snapshot(
                price = price,
                change = WidgetDataStore.getChange24h(context),
                symbol = WidgetDataStore.getCurrencySymbol(context),
                range = range,
                series = series,
                updatedAt = updatedAt
            )
        }

        private fun updateWidget(context: Context, manager: AppWidgetManager, widgetId: Int) {
            val data = load(context)

            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android 12+: provide all three layouts; system picks based on actual size.
                // Cutoffs match iOS widget families: 2x2 small, 4x2 medium, 4x4 large.
                val small = buildView(context, Size.SMALL, data)
                val medium = buildView(context, Size.MEDIUM, data)
                val large = buildView(context, Size.LARGE, data)
                RemoteViews(
                    mapOf(
                        SizeF(110f, 110f) to small,
                        SizeF(240f, 110f) to medium,
                        SizeF(240f, 240f) to large
                    )
                )
            } else {
                val opts = manager.getAppWidgetOptions(widgetId)
                val w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                val h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
                val size = when {
                    w >= 240 && h >= 240 -> Size.LARGE
                    w >= 240 -> Size.MEDIUM
                    else -> Size.SMALL
                }
                buildView(context, size, data)
            }

            manager.updateAppWidget(widgetId, views)
        }

        private fun buildView(context: Context, size: Size, data: Snapshot): RemoteViews {
            val price = data.price
            val symbol = data.symbol
            // Small: the API's 24h change. Medium and large: the change across the charted range, as on iOS.
            val change = if (size == Size.SMALL) data.change.toDouble() else data.rangeChange
            val layoutId = when (size) {
                Size.LARGE -> R.layout.widget_price_large
                Size.MEDIUM -> R.layout.widget_price_medium
                Size.SMALL -> R.layout.widget_price
            }
            val views = RemoteViews(context.packageName, layoutId)

            val logoPx = when (size) {
                Size.SMALL -> 36
                Size.MEDIUM -> 24
                Size.LARGE -> 28
            }
            views.setImageViewBitmap(R.id.price_logo, WidgetUtils.getCircularLogo(context, logoPx))

            if (price > 0) {
                val format = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
                    minimumFractionDigits = 2
                    maximumFractionDigits = 2
                }
                views.setTextViewText(R.id.price_value, "$symbol${format.format(price)}")
            } else {
                views.setTextViewText(R.id.price_value, "Open Monero One")
            }

            if (price > 0 && change != null) {
                val sign = if (change >= 0) "+" else ""
                views.setTextViewText(R.id.price_change, " $sign${String.format("%.2f", change)}% ")
                val changeColor = if (change >= 0) 0xFF34C759.toInt() else 0xFFFF383C.toInt()
                val badgeBg = if (change >= 0) R.drawable.widget_badge_green else R.drawable.widget_badge_red
                views.setTextColor(R.id.price_change, changeColor)
                views.setInt(R.id.price_change, "setBackgroundResource", badgeBg)
                views.setViewVisibility(R.id.price_change, View.VISIBLE)
            } else {
                views.setViewVisibility(R.id.price_change, View.GONE)
            }

            if (size != Size.SMALL) {
                renderRangeRow(context, views, data.range)
                val chart = data.chart
                if (chart != null) {
                    val bitmap = if (size == Size.LARGE) {
                        val axis = WidgetPriceCharts.timeRange(data.range)?.axis ?: ChartTimeAxis.DAY
                        renderFullChart(context, chart, axis, symbol, 800, 600)
                    } else {
                        renderSparkline(context, chart, 400, 200)
                    }
                    views.setImageViewBitmap(R.id.price_chart, bitmap)
                    views.setViewVisibility(R.id.price_chart, View.VISIBLE)
                    views.setViewVisibility(R.id.price_chart_unavailable, View.GONE)
                } else {
                    views.setViewVisibility(R.id.price_chart, View.GONE)
                    views.setTextViewText(R.id.price_chart_unavailable, tr("Chart data unavailable"))
                    views.setViewVisibility(R.id.price_chart_unavailable, if (price > 0) View.VISIBLE else View.GONE)
                }

                // The high and low of the charted range.
                if (size == Size.MEDIUM && price > 0 && chart != null) {
                    val compact = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
                        maximumFractionDigits = 0
                    }
                    views.setTextViewText(
                        R.id.price_hilo,
                        "↑ $symbol${compact.format(chart.prices.max())}   ↓ $symbol${compact.format(chart.prices.min())}"
                    )
                    views.setViewVisibility(R.id.price_hilo, View.VISIBLE)
                }
            }

            if (size == Size.LARGE && data.updatedAt > 0) {
                val ago = formatRelative(System.currentTimeMillis() - data.updatedAt)
                views.setTextViewText(R.id.price_updated, "Updated $ago ago")
                views.setViewVisibility(R.id.price_updated, View.VISIBLE)
            }

            val intent = Intent(context, MainActivity::class.java)
            val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widget_price_root, pending)

            return views
        }

        /**
         * 24H 1W 1M 1Y: the selected range semibold in brand, the others medium in secondary
         * (iOS rangeRow). TalkBack says each range's name, and "Selected" on the shown one.
         */
        private fun renderRangeRow(context: Context, views: RemoteViews, selected: String) {
            WidgetPriceCharts.RANGES.forEachIndexed { index, key ->
                val id = RANGE_VIEWS[index]
                val isSelected = key == selected
                val title = tr(RANGE_TITLES[index])
                views.setTextViewText(
                    id,
                    if (isSelected) SpannableString(title).apply {
                        setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else title
                )
                views.setTextColor(id, if (isSelected) orange(context) else 0xFF8E8E93.toInt())
                val spoken = tr(WidgetPriceCharts.timeRange(key)?.axis?.spokenName ?: key)
                views.setContentDescription(id, if (isSelected) "$spoken, ${tr("Selected")}" else spoken)
                val intent = Intent(context, PriceWidgetReceiver::class.java)
                    .setAction(ACTION_SELECT_RANGE)
                    .putExtra(EXTRA_RANGE, key)
                val pending = PendingIntent.getBroadcast(
                    context, RANGE_REQUEST_CODE + index, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                views.setOnClickPendingIntent(id, pending)
            }
        }

        private const val RANGE_REQUEST_CODE = 100

        private fun formatRelative(deltaMs: Long): String {
            val seconds = deltaMs / 1000
            return when {
                seconds < 60 -> "${seconds.coerceAtLeast(1)}s"
                seconds < 3600 -> "${seconds / 60}m"
                seconds < 86400 -> "${seconds / 3600}h"
                else -> "${seconds / 86400}d"
            }
        }

        /** x of [time] on a plot from [left] to [right] spanning the series' first to last time. */
        private fun xOf(time: Long, series: WidgetPriceSeries, left: Float, right: Float): Float {
            val start = series.times.first()
            val span = (series.times.last() - start).coerceAtLeast(1L)
            return left + (time - start).toFloat() / span * (right - left)
        }

        /**
         * The app chart's marks: straight segments through every raw sample at its own time,
         * a brand line over a brand fill that fades from 40% to 0.
         */
        private fun drawSeries(
            context: Context, canvas: Canvas, series: WidgetPriceSeries,
            left: Float, top: Float, right: Float, bottom: Float
        ) {
            val domain = ChartMath.chartYDomain(series.prices)
            val yRange = (domain.endInclusive - domain.start).takeIf { it > 0 } ?: 1.0
            val linePaint = Paint().apply {
                color = orange(context)
                strokeWidth = 4f
                style = Paint.Style.STROKE
                isAntiAlias = true
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val fillPaint = Paint().apply {
                shader = LinearGradient(
                    0f, top, 0f, bottom,
                    (orange(context) and 0x00FFFFFF) or 0x66000000, // 40% brand
                    0x00000000,
                    Shader.TileMode.CLAMP
                )
                style = Paint.Style.FILL
                isAntiAlias = true
            }
            val linePath = Path()
            val fillPath = Path()
            series.times.forEachIndexed { i, time ->
                val x = xOf(time, series, left, right)
                val y = (top + (1.0 - (series.prices[i] - domain.start) / yRange) * (bottom - top)).toFloat()
                if (i == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, bottom)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(xOf(series.times.last(), series, left, right), bottom)
            fillPath.close()
            canvas.drawPath(fillPath, fillPaint)
            canvas.drawPath(linePath, linePaint)
        }

        /**
         * Axes as the app's price chart labels them: time ticks on the range's calendar
         * landmarks, three amount labels on the trailing edge.
         */
        private fun renderFullChart(context: Context, series: WidgetPriceSeries, axis: ChartTimeAxis, symbol: String, width: Int, height: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            // Reserve gutters for axis labels
            val rightGutter = 90f   // Y-axis price labels on right
            val bottomGutter = 30f  // X-axis time labels at bottom
            val topGutter = 18f     // headroom so the top Y-label isn't clipped
            val plotLeft = 0f
            val plotTop = topGutter
            val plotRight = width - rightGutter
            val plotBottom = height - bottomGutter
            val plotH = plotBottom - plotTop

            val domain = ChartMath.chartYDomain(series.prices)
            val yMin = domain.start
            val yMax = domain.endInclusive
            val yRange = (yMax - yMin).takeIf { it > 0 } ?: 1.0

            val labelPaint = Paint().apply {
                color = 0xFF8E8E93.toInt()
                textSize = 22f
                isAntiAlias = true
                typeface = android.graphics.Typeface.MONOSPACE
                textAlign = Paint.Align.LEFT
            }
            val gridPaint = Paint().apply {
                color = 0x408E8E93.toInt()
                strokeWidth = 1f
                isAntiAlias = true
            }

            // Y-axis: 3 labels (max, mid, min) with grid lines; 2 decimals when the span is under 5, as on iOS.
            val amount = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
                val digits = if (yMax - yMin < 5) 2 else 0
                minimumFractionDigits = digits
                maximumFractionDigits = digits
            }
            for (yv in listOf(yMax, (yMin + yMax) / 2, yMin)) {
                val y = (plotTop + (1.0 - (yv - yMin) / yRange) * plotH).toFloat()
                canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
                canvas.drawText("$symbol${amount.format(yv)}", plotRight + 6f, y + labelPaint.textSize / 3f, labelPaint)
            }

            // X-axis: a gridline at each tick; a label starts at its line and is left out where
            // it would run into the one before it or past the plot.
            val startMs = series.times.first()
            val endMs = series.times.last()
            val locale = context.resources.configuration.locales[0]
            val timeZone = TimeZone.getDefault()
            val formats = ChartDateFormats(locale, timeZone, DateFormat.is24HourFormat(context)) { skeleton ->
                DateFormat.getBestDateTimePattern(locale, skeleton)
            }
            var lastEnd = Float.NEGATIVE_INFINITY
            for (tick in axis.ticks(startMs, endMs, timeZone, locale)) {
                val x = xOf(tick, series, plotLeft, plotRight)
                canvas.drawLine(x, plotTop, x, plotBottom, gridPaint)
                val label = formats.tickLabel(axis, tick)
                val left = x + X_LABEL_INSET
                val right = left + labelPaint.measureText(label)
                if (left < lastEnd + X_LABEL_GAP || right > plotRight) continue
                canvas.drawText(label, left, plotBottom + 22f, labelPaint)
                lastEnd = right
            }

            drawSeries(context, canvas, series, plotLeft, plotTop, plotRight, plotBottom)
            return bitmap
        }

        private fun renderSparkline(context: Context, series: WidgetPriceSeries, width: Int, height: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            drawSeries(context, Canvas(bitmap), series, 0f, 0f, width.toFloat(), height.toFloat())
            return bitmap
        }
    }
}
