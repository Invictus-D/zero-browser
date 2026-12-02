package org.zero.browser

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen Material 3 Protection Dashboard presenting persisted privacy & shield counters
 * with 60fps Canvas animations, count-up metrics, weekly activity bars, and category breakdown.
 */
internal object PrivacyDashboardDialog {

    private data class Palette(
        val background: Int,
        val cardSurface: Int,
        val cardSurfaceHigh: Int,
        val primaryContainer: Int,
        val primary: Int,
        val onSurface: Int,
        val onVariant: Int,
        val outline: Int,
        val adsColor: Int,
        val trackersColor: Int,
        val cookiesColor: Int,
        val httpsColor: Int,
        val dataColor: Int,
        val timeColor: Int
    )

    private fun resolvePalette(context: Context): Palette {
        fun themeColor(attr: Int, fallbackRes: Int): Int {
            val typedValue = TypedValue()
            return if (context.theme.resolveAttribute(attr, typedValue, true)) {
                MaterialColors.getColor(context, attr, context.getColor(fallbackRes))
            } else {
                context.getColor(fallbackRes)
            }
        }
        val night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

        return Palette(
            background = themeColor(com.google.android.material.R.attr.colorSurface, R.color.zero_background),
            cardSurface = themeColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.zero_surface),
            cardSurfaceHigh = themeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.zero_surface),
            primaryContainer = themeColor(com.google.android.material.R.attr.colorPrimaryContainer, R.color.zero_surface),
            primary = themeColor(com.google.android.material.R.attr.colorPrimary, R.color.zero_accent),
            onSurface = themeColor(com.google.android.material.R.attr.colorOnSurface, R.color.zero_text),
            onVariant = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.zero_hint),
            outline = themeColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.zero_hint),
            adsColor = if (night) Color.parseColor("#FFFFFF") else Color.parseColor("#121212"),
            trackersColor = if (night) Color.parseColor("#E0E0E0") else Color.parseColor("#383838"),
            cookiesColor = if (night) Color.parseColor("#BDBDBD") else Color.parseColor("#5C5C5C"),
            httpsColor = if (night) Color.parseColor("#9E9E9E") else Color.parseColor("#757575"),
            dataColor = if (night) Color.parseColor("#757575") else Color.parseColor("#9E9E9E"),
            timeColor = if (night) Color.parseColor("#505050") else Color.parseColor("#BDBDBD")
        )
    }

    private fun Int.dp(context: Context): Int =
        (this * context.resources.displayMetrics.density).toInt()

    fun show(
        context: Context,
        prefs: SharedPreferences,
        thirdPartySummaryText: String,
        onShieldToggled: (Boolean) -> Unit,
        onResetCompleted: () -> Unit,
        onRefreshThirdPartySummary: (((String) -> Unit) -> Unit)? = null
    ) {
        val palette = resolvePalette(context)
        val night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val numberFormat = NumberFormat.getIntegerInstance(Locale.US)
        val dialog = Dialog(context)
        dialog.window?.let { win ->
            WindowCompat.setDecorFitsSystemWindows(win, false)
            win.setBackgroundDrawableResource(android.R.color.transparent)
            androidx.core.view.WindowInsetsControllerCompat(win, win.decorView).apply {
                isAppearanceLightStatusBars = !night
                isAppearanceLightNavigationBars = !night
            }
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dialog.dismiss()
                true
            } else false
        }

        val activeAnimators = mutableListOf<ValueAnimator>()

        var shieldEnabled = prefs.getBoolean("adblock_enabled", true)
        var snapshot = PrivacyDashboardStats.readSnapshot(prefs)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, systemBars.top, 0, systemBars.bottom)
            insets
        }

        // Top Bar
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8.dp(context), 8.dp(context), 12.dp(context), 8.dp(context))
        }
        val backBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_arrow_back)
            imageTintList = android.content.res.ColorStateList.valueOf(palette.onSurface)
            background = null
            contentDescription = "Back"
            setOnClickListener { dialog.dismiss() }
        }
        val titleView = TextView(context).apply {
            text = "Protection Dashboard"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.onSurface)
            setPadding(8.dp(context), 0, 8.dp(context), 0)
        }
        val resetBtn = MaterialButton(
            context,
            null,
            com.google.android.material.R.attr.borderlessButtonStyle
        ).apply {
            text = "Reset stats"
            isAllCaps = false
            textSize = 13f
            setTextColor(palette.primary)
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(48.dp(context), 48.dp(context)))
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(resetBtn, LinearLayout.LayoutParams(-2, -2))
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        val scrollView = ScrollView(context).apply {
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(context), 6.dp(context), 16.dp(context), 28.dp(context))
        }
        scrollView.addView(content, LinearLayout.LayoutParams(-1, -2))
        root.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))

        // 1. Animated Shield Hero Card
        val heroCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    blendColors(palette.primaryContainer, palette.cardSurfaceHigh, 0.45f),
                    palette.cardSurface
                )
            ).apply {
                cornerRadius = 24.dp(context).toFloat()
            }
            setPadding(20.dp(context), 20.dp(context), 20.dp(context), 18.dp(context))
        }

        val heroTopRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val shieldHeroView = ShieldHeroView(context, palette)
        heroTopRow.addView(
            shieldHeroView,
            LinearLayout.LayoutParams(82.dp(context), 82.dp(context))
        )

        val heroTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(context), 0, 0, 0)
        }
        val heroTitle = TextView(context).apply {
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.onSurface)
        }
        val heroTotalView = TextView(context).apply {
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.primary)
            setPadding(0, 2.dp(context), 0, 2.dp(context))
        }
        val heroSubtitle = TextView(context).apply {
            textSize = 12.5f
            setTextColor(palette.onVariant)
            text = thirdPartySummaryText
        }
        heroTextCol.addView(heroTitle)
        heroTextCol.addView(heroTotalView)
        heroTextCol.addView(heroSubtitle)
        heroTopRow.addView(heroTextCol, LinearLayout.LayoutParams(0, -2, 1f))
        heroCard.addView(heroTopRow, LinearLayout.LayoutParams(-1, -2))

        val shieldDivider = View(context).apply {
            setBackgroundColor(blendColors(palette.outline, Color.TRANSPARENT, 0.4f))
        }
        heroCard.addView(
            shieldDivider,
            LinearLayout.LayoutParams(-1, 1.dp(context)).apply {
                topMargin = 14.dp(context)
                bottomMargin = 12.dp(context)
            }
        )

        val shieldToggleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val shieldToggleText = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val shieldToggleTitle = TextView(context).apply {
            text = "Zero Shield Protection"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.onSurface)
        }
        val shieldToggleDesc = TextView(context).apply {
            textSize = 12.5f
            setTextColor(palette.onVariant)
        }
        shieldToggleText.addView(shieldToggleTitle)
        shieldToggleText.addView(shieldToggleDesc)
        val shieldSwitch = SwitchCompat(context).apply {
            isChecked = shieldEnabled
        }
        shieldToggleRow.addView(shieldToggleText, LinearLayout.LayoutParams(0, -2, 1f))
        shieldToggleRow.addView(shieldSwitch, LinearLayout.LayoutParams(-2, -2))
        heroCard.addView(shieldToggleRow, LinearLayout.LayoutParams(-1, -2))

        content.addView(
            heroCard,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 14.dp(context) }
        )

        // 2. Stat Metric Cards (3 rows x 2 columns)
        data class MetricCardHolder(
            val valueView: TextView,
            val subView: TextView
        )

        fun createMetricCard(
            title: String,
            accentColor: Int
        ): Pair<LinearLayout, MetricCardHolder> {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        blendColors(accentColor, palette.cardSurfaceHigh, 0.90f),
                        palette.cardSurface
                    )
                ).apply {
                    cornerRadius = 18.dp(context).toFloat()
                }
                setPadding(15.dp(context), 14.dp(context), 15.dp(context), 14.dp(context))
            }

            val badgeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val dotBadge = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accentColor)
                }
            }
            val labelView = TextView(context).apply {
                text = title
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(palette.onVariant)
                setPadding(8.dp(context), 0, 0, 0)
            }
            badgeRow.addView(dotBadge, LinearLayout.LayoutParams(10.dp(context), 10.dp(context)))
            badgeRow.addView(labelView, LinearLayout.LayoutParams(-1, -2))

            val valueView = TextView(context).apply {
                text = "0"
                textSize = 22f
                setTypeface(null, Typeface.BOLD)
                setTextColor(palette.onSurface)
                setPadding(0, 8.dp(context), 0, 2.dp(context))
            }
            val subView = TextView(context).apply {
                textSize = 11.5f
                setTextColor(palette.onVariant)
            }
            card.addView(badgeRow)
            card.addView(valueView)
            card.addView(subView)
            return card to MetricCardHolder(valueView, subView)
        }

        val (trackersCard, trackersMetric) = createMetricCard("Trackers blocked", palette.trackersColor)
        val (adsCard, adsMetric) = createMetricCard("Ads blocked", palette.adsColor)
        val (cookiesCard, cookiesMetric) = createMetricCard("Cookies stripped", palette.cookiesColor)
        val (httpsCard, httpsMetric) = createMetricCard("HTTPS upgrades", palette.httpsColor)
        val (dataCard, dataMetric) = createMetricCard("Est. data saved", palette.dataColor)
        val (timeCard, timeMetric) = createMetricCard("Est. time saved", palette.timeColor)

        fun addMetricRow(left: LinearLayout, right: LinearLayout) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            row.addView(
                left,
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 6.dp(context) }
            )
            row.addView(
                right,
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 6.dp(context) }
            )
            content.addView(
                row,
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12.dp(context) }
            )
        }

        addMetricRow(trackersCard, adsCard)
        addMetricRow(cookiesCard, httpsCard)
        addMetricRow(dataCard, timeCard)

        // 3. Weekly Activity Bar Chart Card
        val chartCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardSurface)
                cornerRadius = 20.dp(context).toFloat()
            }
            setPadding(18.dp(context), 16.dp(context), 18.dp(context), 16.dp(context))
        }
        val chartHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chartTitle = TextView(context).apply {
            text = "7-Day Activity"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.onSurface)
        }
        val chartSummaryPill = TextView(context).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.primary)
        }
        chartHeaderRow.addView(chartTitle, LinearLayout.LayoutParams(0, -2, 1f))
        chartHeaderRow.addView(chartSummaryPill, LinearLayout.LayoutParams(-2, -2))
        chartCard.addView(chartHeaderRow)

        val chartCaption = TextView(context).apply {
            text = "Daily blocked ads, trackers, stripped cookies & HTTPS upgrades"
            textSize = 12f
            setTextColor(palette.onVariant)
            setPadding(0, 2.dp(context), 0, 12.dp(context))
        }
        chartCard.addView(chartCaption)

        val weeklyChartView = WeeklyBarChartView(context, palette)
        chartCard.addView(
            weeklyChartView,
            LinearLayout.LayoutParams(-1, 170.dp(context))
        )
        content.addView(
            chartCard,
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 14.dp(context) }
        )

        // 4. Category Breakdown Donut Chart Card
        val donutCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardSurface)
                cornerRadius = 20.dp(context).toFloat()
            }
            setPadding(18.dp(context), 16.dp(context), 18.dp(context), 16.dp(context))
        }
        val donutTitle = TextView(context).apply {
            text = "Category Breakdown"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(palette.onSurface)
            setPadding(0, 0, 0, 12.dp(context))
        }
        donutCard.addView(donutTitle)

        val donutRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val donutView = CategoryDonutChartView(context, palette)
        donutRow.addView(
            donutView,
            LinearLayout.LayoutParams(136.dp(context), 136.dp(context))
        )
        val legendCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18.dp(context), 0, 0, 0)
        }
        donutRow.addView(legendCol, LinearLayout.LayoutParams(0, -2, 1f))
        donutCard.addView(donutRow, LinearLayout.LayoutParams(-1, -2))

        val accuracyNote = TextView(context).apply {
            text = "Counts reflect real blocked requests & upgrades persisted on this device. " +
                "Data/time savings are derived estimates per blocked request."
            textSize = 11.5f
            setTextColor(palette.onVariant)
            setPadding(0, 12.dp(context), 0, 0)
        }
        donutCard.addView(accuracyNote)
        content.addView(donutCard, LinearLayout.LayoutParams(-1, -2))

        fun addLegendRow(label: String, count: Long, pct: Int, color: Int) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 4.dp(context), 0, 4.dp(context))
            }
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
            }
            val nameView = TextView(context).apply {
                text = label
                textSize = 13f
                setTextColor(palette.onSurface)
                setPadding(8.dp(context), 0, 6.dp(context), 0)
            }
            val countView = TextView(context).apply {
                text = "${numberFormat.format(count)} ($pct%)"
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(palette.onVariant)
            }
            row.addView(dot, LinearLayout.LayoutParams(9.dp(context), 9.dp(context)))
            row.addView(nameView, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(countView, LinearLayout.LayoutParams(-2, -2))
            legendCol.addView(row)
        }

        fun animateCountUp(
            target: Long,
            durationMs: Long,
            formatter: (Long) -> String,
            textView: TextView
        ) {
            if (target <= 0L) {
                textView.text = formatter(0L)
                return
            }
            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = DecelerateInterpolator(2.0f)
                addUpdateListener { va ->
                    val frac = va.animatedFraction
                    val current = (target * frac).toLong().coerceIn(0L, target)
                    textView.text = formatter(current)
                }
            }
            activeAnimators.add(anim)
            anim.start()
        }

        fun updateShieldHeaderVisuals() {
            heroTitle.text = if (shieldEnabled) "Shield Active" else "Shield Paused"
            shieldToggleDesc.text = if (shieldEnabled) {
                "Blocking ads, trackers, scripts & tracker cookies"
            } else {
                "Turn on to resume ad & tracker blocking"
            }
            shieldHeroView.setShieldActive(shieldEnabled)
        }

        fun bindAndAnimateStats(animateCharts: Boolean) {
            activeAnimators.forEach { it.cancel() }
            activeAnimators.clear()

            updateShieldHeaderVisuals()

            val trackers = snapshot.trackersBlocked
            val ads = snapshot.adsBlocked
            val cookies = snapshot.cookiesBlocked
            val https = snapshot.httpsUpgrades
            val total = snapshot.totalBlocked
            val dataBytes = snapshot.estimatedDataSavedBytes
            val timeMs = snapshot.estimatedTimeSavedMs

            trackersMetric.subView.text = "${numberFormat.format(snapshot.scriptsBlocked)} scripts · ${numberFormat.format(snapshot.paramsRemoved)} URL params"
            adsMetric.subView.text = "Banners, popups & ad beacons"
            cookiesMetric.subView.text = "Cross-site tracking headers"
            httpsMetric.subView.text = "Encrypted connection upgrades"
            dataMetric.subView.text = "Derived from blocked payloads"
            timeMetric.subView.text = "Est. load latency avoided"

            val weeklyTotal = snapshot.weeklyActivity.sumOf { it.total }
            chartSummaryPill.text = "7d total: ${numberFormat.format(weeklyTotal)}"

            legendCol.removeAllViews()
            val denom = max(total, 1L)
            addLegendRow("Ads", ads, ((ads * 100L) / denom).toInt(), palette.adsColor)
            addLegendRow("Trackers", trackers, ((trackers * 100L) / denom).toInt(), palette.trackersColor)
            addLegendRow("Cookies", cookies, ((cookies * 100L) / denom).toInt(), palette.cookiesColor)
            addLegendRow("HTTPS", https, ((https * 100L) / denom).toInt(), palette.httpsColor)

            if (animateCharts) {
                animateCountUp(total, 820L, { "${numberFormat.format(it)} protected" }, heroTotalView)
                animateCountUp(trackers, 720L, numberFormat::format, trackersMetric.valueView)
                animateCountUp(ads, 720L, numberFormat::format, adsMetric.valueView)
                animateCountUp(cookies, 720L, numberFormat::format, cookiesMetric.valueView)
                animateCountUp(https, 720L, numberFormat::format, httpsMetric.valueView)
                animateCountUp(dataBytes, 780L, PrivacyDashboardStats::formatBytes, dataMetric.valueView)
                animateCountUp(timeMs, 780L, PrivacyDashboardStats::formatDuration, timeMetric.valueView)

                weeklyChartView.setData(snapshot.weeklyActivity, animate = true)
                donutView.setData(ads, trackers, cookies, https, total, animate = true)
            } else {
                heroTotalView.text = "${numberFormat.format(total)} protected"
                trackersMetric.valueView.text = numberFormat.format(trackers)
                adsMetric.valueView.text = numberFormat.format(ads)
                cookiesMetric.valueView.text = numberFormat.format(cookies)
                httpsMetric.valueView.text = numberFormat.format(https)
                dataMetric.valueView.text = PrivacyDashboardStats.formatBytes(dataBytes)
                timeMetric.valueView.text = PrivacyDashboardStats.formatDuration(timeMs)
                weeklyChartView.setData(snapshot.weeklyActivity, animate = false)
                donutView.setData(ads, trackers, cookies, https, total, animate = false)
            }
        }

        shieldSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (shieldEnabled == isChecked) return@setOnCheckedChangeListener
            shieldEnabled = isChecked
            prefs.edit().putBoolean("adblock_enabled", isChecked).apply()
            onShieldToggled(isChecked)
            updateShieldHeaderVisuals()
        }

        resetBtn.setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle("Reset protection stats?")
                .setMessage("Clear all recorded blocked ad, tracker, cookie, and HTTPS upgrade counts?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset") { _, _ ->
                    PrivacyDashboardStats.reset(prefs)
                    snapshot = PrivacyDashboardStats.readSnapshot(prefs)
                    onResetCompleted()
                    bindAndAnimateStats(animateCharts = true)
                    Toast.makeText(context, "Protection counters reset", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            root.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var refreshScheduled = false
        var isRefreshing = false
        var lastSummaryRefreshMs = 0L

        val refreshRunnable = Runnable {
            refreshScheduled = false
            if (!dialog.isShowing) return@Runnable
            isRefreshing = true
            val latest = try {
                PrivacyDashboardStats.readSnapshot(prefs)
            } finally {
                isRefreshing = false
            }
            if (latest != snapshot) {
                snapshot = latest
                bindAndAnimateStats(animateCharts = false)
            }
            val now = android.os.SystemClock.uptimeMillis()
            if (onRefreshThirdPartySummary != null && now - lastSummaryRefreshMs >= 1000L) {
                lastSummaryRefreshMs = now
                onRefreshThirdPartySummary { updatedSummary ->
                    if (dialog.isShowing && heroSubtitle.text.toString() != updatedSummary) {
                        heroSubtitle.text = updatedSummary
                    }
                }
            }
        }

        fun scheduleLiveRefresh() {
            mainHandler.post {
                if (!dialog.isShowing || isRefreshing || refreshScheduled) return@post
                refreshScheduled = true
                mainHandler.postDelayed(refreshRunnable, 250L)
            }
        }

        val statsListener: () -> Unit = {
            scheduleLiveRefresh()
        }

        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (!dialog.isShowing) return@OnSharedPreferenceChangeListener
            if (key == "adblock_enabled") {
                val updated = prefs.getBoolean("adblock_enabled", true)
                if (updated != shieldEnabled) {
                    shieldEnabled = updated
                    if (shieldSwitch.isChecked != updated) {
                        shieldSwitch.isChecked = updated
                    }
                    updateShieldHeaderVisuals()
                }
            } else if (!isRefreshing && (key == "privacy_daily_activity_v1" ||
                ShieldStatCategory.values().any { it.prefKey == key })
            ) {
                scheduleLiveRefresh()
            }
        }

        dialog.setContentView(root)
        dialog.setCancelable(true)
        dialog.setOnDismissListener {
            mainHandler.removeCallbacksAndMessages(null)
            PrivacyDashboardStats.removeListener(statsListener)
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            activeAnimators.forEach { it.cancel() }
            activeAnimators.clear()
            shieldHeroView.stopAnimations()
            weeklyChartView.stopAnimations()
            donutView.stopAnimations()
        }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        PrivacyDashboardStats.addListener(statsListener)
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        dialog.show()
        dialog.window?.setLayout(-1, -1)

        bindAndAnimateStats(animateCharts = true)
    }

    private fun blendColors(colorA: Int, colorB: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val a = (Color.alpha(colorA) * inv + Color.alpha(colorB) * ratio).toInt()
        val r = (Color.red(colorA) * inv + Color.red(colorB) * ratio).toInt()
        val g = (Color.green(colorA) * inv + Color.green(colorB) * ratio).toInt()
        val b = (Color.blue(colorA) * inv + Color.blue(colorB) * ratio).toInt()
        return Color.argb(a, r, g, b)
    }

    private class ShieldHeroView(
        context: Context,
        private val palette: Palette
    ) : View(context) {
        private var active = true
        private var pulseProgress = 0f
        private var ringSweep = 0f
        private val ringBounds = RectF()
        private val shieldPath = Path()

        private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val shieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.WHITE
        }

        private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pulseProgress = it.animatedFraction
                invalidate()
            }
        }
        private var ringAnimator: ValueAnimator? = null

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
            startEntranceAnimation()
        }

        fun setShieldActive(isActive: Boolean) {
            if (active == isActive && pulseAnimator.isRunning == isActive) return
            active = isActive
            updateShieldShader(width, height)
            if (isActive) {
                if (!pulseAnimator.isRunning) pulseAnimator.start()
            } else {
                pulseAnimator.cancel()
                pulseProgress = 0f
            }
            startEntranceAnimation()
        }

        private fun updateShieldShader(w: Int, h: Int) {
            if (w <= 0 || h <= 0) return
            val cy = h * 0.5f
            val sh = min(w, h) * 0.42f * 0.62f
            val accent = if (active) palette.primary else palette.onVariant
            shieldPaint.shader = LinearGradient(
                0f,
                cy - sh,
                0f,
                cy + sh,
                accent,
                blendColors(accent, Color.BLACK, 0.25f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            updateShieldShader(w, h)
        }

        private fun startEntranceAnimation() {
            ringAnimator?.cancel()
            val target = if (active) 360f else 110f
            ringAnimator = ValueAnimator.ofFloat(0f, target).apply {
                duration = 750L
                interpolator = DecelerateInterpolator(2.0f)
                addUpdateListener {
                    ringSweep = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (active && !pulseAnimator.isRunning) pulseAnimator.start()
        }

        override fun onDetachedFromWindow() {
            stopAnimations()
            super.onDetachedFromWindow()
        }

        fun stopAnimations() {
            pulseAnimator.cancel()
            ringAnimator?.cancel()
            ringAnimator = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val radius = min(width, height) * 0.42f
            val accent = if (active) palette.primary else palette.onVariant

            if (active) {
                val glowAlpha = ((1f - pulseProgress * 0.6f) * 52).toInt()
                pulsePaint.color = Color.argb(
                    glowAlpha,
                    Color.red(accent),
                    Color.green(accent),
                    Color.blue(accent)
                )
                canvas.drawCircle(cx, cy, radius * (0.94f + pulseProgress * 0.14f), pulsePaint)
            }

            val strokeW = radius * 0.14f
            trackPaint.strokeWidth = strokeW
            trackPaint.color = blendColors(palette.outline, Color.TRANSPARENT, 0.55f)
            ringBounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
            canvas.drawArc(ringBounds, 0f, 360f, false, trackPaint)

            arcPaint.strokeWidth = strokeW
            arcPaint.color = accent
            canvas.drawArc(ringBounds, -90f, ringSweep, false, arcPaint)

            // Crisp geometric shield centered in ring
            val sw = radius * 0.52f
            val sh = radius * 0.62f
            shieldPath.reset()
            shieldPath.moveTo(cx, cy - sh)
            shieldPath.lineTo(cx + sw, cy - sh * 0.58f)
            shieldPath.lineTo(cx + sw * 0.88f, cy + sh * 0.12f)
            shieldPath.quadTo(cx + sw * 0.56f, cy + sh * 0.72f, cx, cy + sh)
            shieldPath.quadTo(cx - sw * 0.56f, cy + sh * 0.72f, cx - sw * 0.88f, cy + sh * 0.12f)
            shieldPath.lineTo(cx - sw, cy - sh * 0.58f)
            shieldPath.close()

            canvas.drawPath(shieldPath, shieldPaint)

            checkPaint.strokeWidth = strokeW * 0.68f
            if (active) {
                canvas.drawLine(cx - sw * 0.34f, cy + sh * 0.04f, cx - sw * 0.06f, cy + sh * 0.32f, checkPaint)
                canvas.drawLine(cx - sw * 0.06f, cy + sh * 0.32f, cx + sw * 0.38f, cy - sh * 0.22f, checkPaint)
            } else {
                canvas.drawLine(cx - sw * 0.28f, cy - sh * 0.18f, cx + sw * 0.28f, cy + sh * 0.26f, checkPaint)
            }
        }
    }

    private class WeeklyBarChartView(
        context: Context,
        private val palette: Palette
    ) : View(context) {
        private var days: List<DailyShieldActivity> = emptyList()
        private var animProgress = 1f
        private var animator: ValueAnimator? = null
        private val barRect = RectF()
        private val barRadius = 6f * context.resources.displayMetrics.density

        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1f * context.resources.displayMetrics.density
            color = blendColors(palette.outline, Color.TRANSPARENT, 0.55f)
        }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val emptyBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = blendColors(palette.outline, Color.TRANSPARENT, 0.7f)
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics)
            color = palette.onVariant
        }
        private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, context.resources.displayMetrics)
            typeface = Typeface.DEFAULT_BOLD
            color = palette.onSurface
        }

        fun setData(data: List<DailyShieldActivity>, animate: Boolean) {
            days = data
            animator?.cancel()
            if (animate) {
                animProgress = 0f
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 720L
                    interpolator = DecelerateInterpolator(2.2f)
                    addUpdateListener {
                        animProgress = it.animatedFraction
                        invalidate()
                    }
                    start()
                }
            } else {
                animProgress = 1f
                invalidate()
            }
        }

        fun stopAnimations() {
            animator?.cancel()
            animator = null
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0) {
                val density = resources.displayMetrics.density
                val topPad = 20f * density
                val chartBottom = h - 22f * density
                barPaint.shader = LinearGradient(
                    0f,
                    topPad,
                    0f,
                    chartBottom,
                    palette.primary,
                    blendColors(palette.primary, palette.trackersColor, 0.45f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun onDetachedFromWindow() {
            stopAnimations()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (days.isEmpty() || width <= 0 || height <= 0) return

            val density = resources.displayMetrics.density
            val topPad = 20f * density
            val bottomLabelH = 22f * density
            val chartBottom = height - bottomLabelH
            val chartHeight = (chartBottom - topPad).coerceAtLeast(10f)

            canvas.drawLine(0f, topPad + chartHeight * 0.5f, width.toFloat(), topPad + chartHeight * 0.5f, gridPaint)
            canvas.drawLine(0f, chartBottom, width.toFloat(), chartBottom, gridPaint)

            val maxVal = max(1L, days.maxOf { it.total })
            val colW = width.toFloat() / days.size
            val barW = min(colW * 0.44f, 22f * density)

            days.forEachIndexed { index, day ->
                val cx = colW * index + colW * 0.5f
                val left = cx - barW * 0.5f
                val right = cx + barW * 0.5f

                if (day.total <= 0L) {
                    val stubTop = chartBottom - 4f * density
                    barRect.set(left, stubTop, right, chartBottom)
                    canvas.drawRoundRect(barRect, barRadius * 0.5f, barRadius * 0.5f, emptyBarPaint)
                } else {
                    val ratio = day.total.toFloat() / maxVal.toFloat()
                    val h = (chartHeight * ratio * animProgress).coerceAtLeast(6f * density)
                    val top = chartBottom - h
                    barRect.set(left, top, right, chartBottom)
                    canvas.drawRoundRect(barRect, barRadius, barRadius, barPaint)

                    if (animProgress > 0.75f) {
                        val txtAlpha = (((animProgress - 0.75f) / 0.25f) * 255).toInt().coerceIn(0, 255)
                        valuePaint.alpha = txtAlpha
                        canvas.drawText(day.total.toString(), cx, top - 6f * density, valuePaint)
                    }
                }

                labelPaint.typeface = if (index == days.lastIndex) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                labelPaint.color = if (index == days.lastIndex) palette.onSurface else palette.onVariant
                canvas.drawText(day.shortLabel, cx, height - 5f * density, labelPaint)
            }
        }
    }

    private class CategoryDonutChartView(
        context: Context,
        private val palette: Palette
    ) : View(context) {
        private var slices: List<Pair<Long, Int>> = emptyList()
        private var totalCount: Long = 0L
        private var sweepFactor = 1f
        private var animator: ValueAnimator? = null
        private val arcRect = RectF()

        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.BUTT
        }
        private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = blendColors(palette.outline, Color.TRANSPARENT, 0.5f)
        }
        private val centerValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f, context.resources.displayMetrics)
            typeface = Typeface.DEFAULT_BOLD
            color = palette.onSurface
        }
        private val centerLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics)
            color = palette.onVariant
        }

        fun setData(
            ads: Long,
            trackers: Long,
            cookies: Long,
            https: Long,
            total: Long,
            animate: Boolean
        ) {
            totalCount = total
            slices = listOf(
                ads to palette.adsColor,
                trackers to palette.trackersColor,
                cookies to palette.cookiesColor,
                https to palette.httpsColor
            ).filter { it.first > 0L }

            animator?.cancel()
            if (animate) {
                sweepFactor = 0f
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 820L
                    interpolator = DecelerateInterpolator(2.0f)
                    addUpdateListener {
                        sweepFactor = it.animatedFraction
                        invalidate()
                    }
                    start()
                }
            } else {
                sweepFactor = 1f
                invalidate()
            }
        }

        fun stopAnimations() {
            animator?.cancel()
            animator = null
        }

        override fun onDetachedFromWindow() {
            stopAnimations()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val strokeW = min(width, height) * 0.16f
            val r = min(width, height) * 0.5f - strokeW * 0.65f
            val cx = width * 0.5f
            val cy = height * 0.5f
            arcRect.set(cx - r, cy - r, cx + r, cy + r)

            ringPaint.strokeWidth = strokeW
            emptyPaint.strokeWidth = strokeW

            if (totalCount <= 0L || slices.isEmpty()) {
                canvas.drawArc(arcRect, 0f, 360f, false, emptyPaint)
            } else {
                val totalAllowedSweep = 360f * sweepFactor
                var startAngle = -90f
                val gapDeg = if (slices.size > 1) 2.5f else 0f
                var consumed = 0f
                for ((value, color) in slices) {
                    val fullSlice = (value.toFloat() / totalCount.toFloat()) * 360f
                    val visible = min(fullSlice, (totalAllowedSweep - consumed).coerceAtLeast(0f))
                    if (visible > gapDeg) {
                        ringPaint.color = color
                        canvas.drawArc(arcRect, startAngle, visible - gapDeg, false, ringPaint)
                    }
                    startAngle += fullSlice
                    consumed += fullSlice
                    if (consumed >= totalAllowedSweep) break
                }
            }

            canvas.drawText(totalCount.toString(), cx, cy + 4f * resources.displayMetrics.density, centerValuePaint)
            canvas.drawText("Total", cx, cy + 19f * resources.displayMetrics.density, centerLabelPaint)
        }
    }
}
