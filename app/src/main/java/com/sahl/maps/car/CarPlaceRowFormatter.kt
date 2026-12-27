package com.sahl.maps.car

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.CarColor
import androidx.car.app.model.Row
import androidx.lifecycle.Lifecycle
import com.sahl.maps.R
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.NavState
import com.sahl.maps.data.PlaceCategory
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.nav.GeoMath
import com.sahl.maps.ui.Formatters
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Shared, crash-proof Android Auto row formatting, coordinate validation, address cleaning,
 * icon/tint selection, and host content-limit helpers for Recents, Favorites, and Place Lists.
 */
internal object CarPlaceRowFormatter {

    internal const val MAX_ROWS = 6
    internal const val GPS_REFRESH_MIN_MOVE_METERS = 150.0

    internal enum class PlaceRole {
        HOME,
        WORK,
        FAVORITE,
        RECENT,
        CATEGORY_SEARCH
    }

    internal data class IconSpec(
        @DrawableRes val resId: Int,
        val tint: CarColor
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private val POSTAL_ONLY_REGEX = Regex(
        """^(?:p\.?\s*o\.?\s*box\s*\d+|ص\.?\s*ب\.?\s*\d+|\d{4,6}(?:-\d{4})?|[a-z]{1,2}\d{1,2}[a-z]?\s*\d[a-z]{2})$""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_POSTAL_REGEX = Regex(
        """(?:,?\s+(?:p\.?\s*o\.?\s*box\s*\d+|ص\.?\s*ب\.?\s*\d+|\d{5}(?:-\d{4})?))+$""",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    private val COUNTRY_TAILS = setOf(
        "qatar", "state of qatar", "qa", "قطر", "دوله قطر",
        "uae", "united arab emirates", "الامارات", "الامارات العربيه المتحده",
        "saudi arabia", "kingdom of saudi arabia", "ksa", "السعوديه", "المملكه العربيه السعوديه",
        "kuwait", "الكويت", "دوله الكويت",
        "bahrain", "البحرين", "مملكه البحرين",
        "oman", "عمان", "سلطنه عمان",
        "egypt", "مصر", "جمهوريه مصر العربيه",
        "jordan", "الاردن",
        "usa", "us", "united states", "united states of america",
        "uk", "united kingdom", "great britain"
    )

    fun isValidPoint(point: GeoPoint?): Boolean =
        point != null &&
            point.lat.isFinite() &&
            point.lon.isFinite() &&
            point.lat in -90.0..90.0 &&
            point.lon in -180.0..180.0

    fun cleanTitle(place: PlaceResult?): String? =
        place?.displayTitle?.trim()?.takeIf { it.isNotEmpty() }

    fun isValidPlace(place: PlaceResult?): Boolean =
        place != null && cleanTitle(place) != null && isValidPoint(place.point)

    /**
     * Returns the live GPS position only when a valid fix exists with finite coordinates;
     * returns null when location is off or unfixed so screens never fabricate distances.
     */
    fun resolveValidOrigin(state: NavState?): GeoPoint? {
        if (state == null || !state.hasLocationFix) return null
        return state.displayLocation.takeIf { isValidPoint(it) }
    }

    fun resolveContentLimit(carContext: CarContext, constraintType: Int): Int {
        val hostLimit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(constraintType)
        }.getOrDefault(MAX_ROWS)
        return minOf(hostLimit, MAX_ROWS).coerceAtLeast(1)
    }

    fun computeDistanceMeters(origin: GeoPoint?, place: PlaceResult): Int? {
        if (!isValidPoint(origin) || !isValidPoint(place.point)) return null
        val meters = GeoMath.distanceMeters(origin!!, place.point)
        if (!meters.isFinite() || meters < 0.0) return null
        return meters.toInt()
    }

    fun formatDistanceText(context: Context, origin: GeoPoint?, place: PlaceResult): String? {
        val meters = computeDistanceMeters(origin, place) ?: return null
        return Formatters.formatDistance(context, meters)
    }

    /**
     * Formats along-route stop detour summary (e.g. "+2 min · 8.4 km ahead" or "On route · 3.1 km ahead")
     * when [PlaceResult.alongRouteMeters] is populated.
     */
    fun formatDetourMetaLine(context: Context, place: PlaceResult): String? {
        val aheadM = place.alongRouteMeters ?: return null
        val aheadText = Formatters.formatDistance(context, aheadM.coerceAtLeast(0))
        val detourSec = place.detourSeconds
        return if (detourSec != null && detourSec >= 60) {
            val detourMin = (detourSec / 60).coerceAtLeast(1)
            context.getString(R.string.stop_detour_fmt, detourMin, aheadText)
        } else {
            context.getString(R.string.stop_on_route_fmt, aheadText)
        }
    }

    fun joinMetaLine(first: String?, second: String?): String {
        val a = first?.trim().orEmpty()
        val b = second?.trim().orEmpty()
        return when {
            a.isNotEmpty() && b.isNotEmpty() -> "$a \u00b7 $b"
            a.isNotEmpty() -> a
            b.isNotEmpty() -> b
            else -> ""
        }
    }

    /**
     * Trims noisy country names, postal/ZIP tails, and title duplicates to produce a crisp
     * street/district line for Android Auto rows.
     */
    fun cleanAddressForCar(rawAddress: String?, title: String): String {
        val trimmed = rawAddress?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""

        val normTitle = SearchCoordinateHelper.normalizePlaceName(title)
        val rawSegments = trimmed.split(',', '\u060C')
            .map { seg ->
                MULTI_SPACE_REGEX.replace(
                    TRAILING_POSTAL_REGEX.replace(seg.trim(), "").trim(),
                    " "
                ).trim(' ', '-', '\u00b7', '\u2022', ',', '\u060C')
            }
            .filter { it.isNotEmpty() }
            .toMutableList()

        // Strip trailing country names and standalone postal codes
        while (rawSegments.isNotEmpty()) {
            val last = rawSegments.last()
            val normLast = SearchCoordinateHelper.normalizePlaceName(last)
            if (normLast in COUNTRY_TAILS || POSTAL_ONLY_REGEX.matches(last)) {
                rawSegments.removeAt(rawSegments.lastIndex)
            } else {
                break
            }
        }

        // Remove any remaining standalone postal code segments
        val filtered = rawSegments.filterNot { seg ->
            POSTAL_ONLY_REGEX.matches(seg) ||
                SearchCoordinateHelper.normalizePlaceName(seg) in COUNTRY_TAILS
        }

        // Drop leading segment if it duplicates the row title
        val withoutTitleDup = if (filtered.isNotEmpty() &&
            normTitle.isNotEmpty() &&
            SearchCoordinateHelper.normalizePlaceName(filtered.first()) == normTitle
        ) {
            filtered.drop(1)
        } else {
            filtered
        }

        // Deduplicate normalized segments and keep at most 2 concise street/district tokens
        val deduped = ArrayList<String>(2)
        val seen = HashSet<String>(4)
        for (seg in withoutTitleDup) {
            val norm = SearchCoordinateHelper.normalizePlaceName(seg)
            if (norm.isNotEmpty() && norm != normTitle && seen.add(norm)) {
                deduped.add(seg)
                if (deduped.size >= 2) break
            }
        }
        if (deduped.isEmpty()) return ""

        val isArabicOnly = deduped.any { SearchCoordinateHelper.containsArabic(it) } &&
            deduped.none { seg -> seg.any { it in 'A'..'Z' || it in 'a'..'z' } }
        val separator = if (isArabicOnly) "\u060C " else ", "
        return deduped.joinToString(separator)
    }

    /**
     * Formats concise localized relative recency (Just now, 12m ago, 2h ago, Yesterday, 3d ago, or short date).
     */
    fun formatRelativeRecency(
        context: Context,
        lastVisitedAtMillis: Long,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String? {
        if (lastVisitedAtMillis <= 0L) return null
        val diffMs = nowMillis - lastVisitedAtMillis
        if (diffMs < 2L * 60_000L) {
            return context.getString(R.string.car_time_just_now)
        }
        val diffMin = diffMs / 60_000L
        if (diffMin < 60L) {
            return context.getString(R.string.car_time_min_ago_fmt, diffMin.toInt())
        }

        val dayDiff = calendarDayDiff(lastVisitedAtMillis, nowMillis, timeZone)
        if (dayDiff <= 0 && diffMs < 24L * 3_600_000L) {
            val hours = (diffMs / 3_600_000L).toInt().coerceAtLeast(1)
            return context.getString(R.string.car_time_hr_ago_fmt, hours)
        }
        if (dayDiff == 1) {
            return context.getString(R.string.time_yesterday)
        }
        if (dayDiff == 2) {
            return context.getString(R.string.car_time_two_days_ago)
        }
        if (dayDiff in 3..6) {
            return context.getString(R.string.car_time_days_ago_fmt, dayDiff)
        }
        val locale = context.resources.configuration.locales.get(0) ?: Locale.getDefault()
        return SimpleDateFormat("d MMM", locale).apply {
            this.timeZone = timeZone
        }.format(Date(lastVisitedAtMillis))
    }

    private fun calendarDayDiff(earlierMs: Long, laterMs: Long, tz: TimeZone): Int {
        val c1 = Calendar.getInstance(tz).apply {
            timeInMillis = earlierMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val c2 = Calendar.getInstance(tz).apply {
            timeInMillis = laterMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val diffDays = ((c2.timeInMillis - c1.timeInMillis) + 43_200_000L) / 86_400_000L
        return diffDays.toInt().coerceAtLeast(0)
    }

    /**
     * Resolves a distinct crisp Sahl vector icon and a standard Car App Library tint color
     * ([CarColor.DEFAULT], [CarColor.PRIMARY], [CarColor.GREEN], or [CarColor.YELLOW]).
     */
    fun resolveIconSpec(place: PlaceResult, role: PlaceRole): IconSpec {
        when (role) {
            PlaceRole.HOME -> return IconSpec(R.drawable.ic_home, CarColor.PRIMARY)
            PlaceRole.WORK -> return IconSpec(R.drawable.ic_work, CarColor.PRIMARY)
            else -> Unit
        }

        val haystack = buildString {
            append(place.category.orEmpty())
            append(' ')
            append(place.name)
            append(' ')
            append(place.brand.orEmpty())
        }.lowercase(Locale.ROOT)

        return when {
            containsAny(haystack, "mosque", "masjid", "مسجد", "جامع") ->
                IconSpec(R.drawable.ic_mosque, CarColor.GREEN)
            containsAny(haystack, "hospital", "clinic", "medical", "health", "مستشفى", "عيادة", "مركز صحي", "طبي") ->
                IconSpec(R.drawable.ic_hospital, CarColor.PRIMARY)
            containsAny(haystack, "pharmacy", "صيدلية") ->
                IconSpec(R.drawable.ic_pharmacy, CarColor.GREEN)
            containsAny(haystack, "fuel", "gas", "petrol", "woqod", "وقود", "بنزين", "محطة") ->
                IconSpec(R.drawable.ic_fuel, CarColor.YELLOW)
            containsAny(haystack, "restaurant", "food", "cafe", "coffee", "bakery", "dining", "burger", "مطعم", "مقهى", "كافيه", "مخبز") ||
                place.savedCategory == PlaceCategory.FOOD ->
                IconSpec(R.drawable.ic_food, CarColor.YELLOW)
            place.savedCategory == PlaceCategory.WORK ->
                IconSpec(R.drawable.ic_work, CarColor.PRIMARY)
            place.savedCategory == PlaceCategory.SERVICES ->
                IconSpec(R.drawable.ic_hospital, CarColor.PRIMARY)
            place.savedCategory == PlaceCategory.FAMILY ->
                IconSpec(R.drawable.ic_home, CarColor.PRIMARY)
            role == PlaceRole.FAVORITE ->
                IconSpec(R.drawable.ic_star, CarColor.YELLOW)
            role == PlaceRole.RECENT ->
                IconSpec(R.drawable.ic_recent_clock, CarColor.DEFAULT)
            else ->
                IconSpec(R.drawable.ic_pin, CarColor.DEFAULT)
        }
    }

    private fun containsAny(text: String, vararg keywords: String): Boolean =
        keywords.any { text.contains(it) }

    fun favoriteBadgeLabel(context: Context, place: PlaceResult, role: PlaceRole): String = when (role) {
        PlaceRole.HOME -> context.getString(R.string.chip_home)
        PlaceRole.WORK -> context.getString(R.string.chip_work)
        else -> place.effectiveFavoriteCategory.ifBlank {
            when (place.savedCategory) {
                PlaceCategory.FAVORITES -> context.getString(R.string.car_badge_saved)
                else -> context.getString(com.sahl.maps.ui.placeCategoryLabelRes(place.savedCategory))
            }
        }
    }

    /**
     * Defensively builds a 2-line [ListTemplate] [Row] with [Row.IMAGE_TYPE_ICON] and standard
     * Car App Library tint colors. If rich formatting fails for any reason, falls back cleanly
     * to a minimal title-only clickable [Row] so the car head unit never crashes.
     */
    fun buildListRowSafe(
        context: Context,
        title: String,
        subtitleLine1: String?,
        subtitleLine2: String?,
        iconSpec: IconSpec,
        onClick: () -> Unit,
        richOverride: (() -> Row)? = null
    ): Row {
        val safeTitle = title.trim().ifEmpty { context.getString(R.string.car_navigate_title) }
        return runCatching {
            if (richOverride != null) return@runCatching richOverride()
            val rowBuilder = Row.Builder()
                .setTitle(safeTitle)
                .setImage(
                    CarIconCache.get(context, iconSpec.resId, iconSpec.tint),
                    Row.IMAGE_TYPE_ICON
                )
                .setOnClickListener(onClick)

            // Strictly <= 2 addText() calls per Car App Library Row invariant
            val line1 = subtitleLine1?.trim().orEmpty()
            val line2 = subtitleLine2?.trim().orEmpty()
            var textLines = 0
            if (line1.isNotEmpty() && textLines < 2) {
                rowBuilder.addText(line1)
                textLines++
            }
            if (line2.isNotEmpty() && textLines < 2) {
                rowBuilder.addText(line2)
            }
            rowBuilder.build()
        }.getOrElse {
            Row.Builder()
                .setTitle(safeTitle)
                .setOnClickListener(onClick)
                .build()
        }
    }

    /**
     * Safely calls [Screen.invalidate] on the Main thread ONLY when the screen lifecycle is at
     * least [Lifecycle.State.STARTED].
     */
    fun safeInvalidate(screen: Screen) {
        if (!screen.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (screen.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                screen.invalidate()
            }
        } else {
            mainHandler.post {
                if (screen.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    screen.invalidate()
                }
            }
        }
    }

    fun shouldRefreshForGpsChange(previous: GeoPoint?, current: GeoPoint?): Boolean {
        if (previous == null && current == null) return false
        if (previous == null || current == null) return true
        val moved = GeoMath.distanceMeters(previous, current)
        return !moved.isFinite() || moved >= GPS_REFRESH_MIN_MOVE_METERS
    }
}
