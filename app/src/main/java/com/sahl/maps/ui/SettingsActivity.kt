package com.sahl.maps.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.text.method.PasswordTransformationMethod
import android.transition.TransitionManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.aly.typography.ArabicDialogBuilder
import com.aly.typography.ArabicFonts
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.sahl.maps.BuildConfig
import com.sahl.maps.ui.settings.*
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.CloudSyncManager
import com.sahl.maps.data.CrashLogStore
import com.sahl.maps.data.DeviceSetupEvaluator
import com.sahl.maps.data.FederatedSearchEngine
import com.sahl.maps.data.GooglePlacesDiagnosticStatus
import com.sahl.maps.data.GoogleTakeoutImporter
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.OfflineRegionManager
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

class SettingsActivity : AppCompatActivity() {

    internal data class SetupRowViews(
        val subtitle: TextView,
        val statusPill: TextView
    )

    internal data class SettingsSectionEntry(
        val key: SettingsAccordionPolicy.Section,
        val container: LinearLayout,
        val body: LinearLayout,
        val chevron: ImageView,
        val summaryView: TextView,
        var defaultExpanded: Boolean,
        val searchTokens: MutableList<String> = mutableListOf()
    )

    internal lateinit var offlineListContainer: LinearLayout
    private lateinit var tvOfflineStatus: TextView
    private lateinit var offlineProgressBar: ProgressBar
    private lateinit var btnCancelOffline: MaterialButton
    private lateinit var btnDownloadOffline: MaterialButton
    internal lateinit var tvCameraTotal: TextView
    internal lateinit var tvCameraStatus: TextView
    internal var tvSetupSummary: TextView? = null
    internal var tvHeroSetupPill: TextView? = null
    private var tvHeroThemePill: TextView? = null
    internal var tvHeroCloudPill: TextView? = null
    internal var tvTopBarReadyBadge: TextView? = null
    internal val sectionEntries = linkedMapOf<SettingsAccordionPolicy.Section, SettingsSectionEntry>()
    internal var setupGpsRow: SetupRowViews? = null
    internal var setupLocPermRow: SetupRowViews? = null
    internal var setupNotifRow: SetupRowViews? = null
    internal var setupBatteryRow: SetupRowViews? = null
    internal var setupTtsRow: SetupRowViews? = null
    internal var lastSetupSnapshot: DeviceSetupEvaluator.Snapshot? = null
    internal var fineLocationRequestedOnce = false
    internal var notificationRequestedOnce = false
    internal val mainHandler = Handler(Looper.getMainLooper())
    private val ttsRecheckRunnable = Runnable {
        if (!isFinishing && !isDestroyed) refreshDeviceSetupCard()
    }
    internal lateinit var uiPalette: SahlUiPalette
    private var activeDownloadHandle: OfflineRegionManager.DownloadHandle? = null
    internal var loadedOfflineRegionNames: List<String> = emptyList()
    internal var takeoutImportJob: kotlinx.coroutines.Job? = null
    internal lateinit var cloudSync: CloudSyncManager
    internal lateinit var accountSyncCardContainer: LinearLayout
    internal var signingIn = false
    private val cloudStateListener: () -> Unit = {
        if (!isFinishing && !isDestroyed) renderAccountSyncCard()
    }

    internal val fineLocationPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshDeviceSetupCard()
        }

    internal val notificationPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshDeviceSetupCard()
        }

    private val exportCamerasLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) return@registerForActivityResult
            val app = application as SahlMapsApp
            val json = app.cameraStore.exportCustomJson()
            runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                Toast.makeText(this, R.string.settings_cameras_exported, Toast.LENGTH_SHORT).show()
            }
        }

    private val importCamerasLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val app = application as SahlMapsApp
            val fileName = resolveDocumentDisplayName(uri)
        val lines = runCatching {
            // Async import keeps large CSV/GeoJSON/KML files off the main thread.
            lifecycleScope.launch(Dispatchers.IO) {
                val readRes = runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("Unable to read selected file.")
                }
                val importRes = readRes.mapCatching { content ->
                    app.cameraStore.importCustomFileDetailed(content, fileNameHint = fileName).getOrThrow()
                }
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    importRes.onSuccess { report ->
                        refreshCameraStatus(app)
                        Toast.makeText(
                            this@SettingsActivity,
                            resources.getQuantityString(
                                R.plurals.settings_cameras_import_report_fmt,
                                report.duplicateCount,
                                report.format,
                                report.addedCount,
                                report.parsedCount,
                                report.duplicateCount
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        val reason = err.message?.take(140).orEmpty()
                            .ifBlank { getString(R.string.settings_cameras_import_unsupported) }
                        Toast.makeText(
                            this@SettingsActivity,
                            getString(R.string.settings_cameras_import_failed_fmt, reason),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
        lines.onFailure {
            Toast.makeText(
                this,
                getString(
                    R.string.settings_cameras_import_failed_fmt,
                    getString(R.string.settings_cameras_import_read_error)
                ),
                Toast.LENGTH_LONG
            ).show()
        }
        }

    internal val importTakeoutLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            startGoogleTakeoutImport(uri)
        }

    internal fun isAccountSyncCardInitialized(): Boolean = ::accountSyncCardContainer.isInitialized
    internal fun areCameraViewsInitialized(): Boolean = ::tvCameraStatus.isInitialized && ::tvCameraTotal.isInitialized

    internal fun resolveDocumentDisplayName(uri: android.net.Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SahlMapsApp
        val prefs = app.prefs
        cloudSync = CloudSyncManager.get(this)

        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val systemDark = uiMode == Configuration.UI_MODE_NIGHT_YES
        val isDark = SahlMapStyles.resolveIsDark(prefs.mapThemeMode, systemDark)
        val pal = SahlUiPalette.of(this, isDark)
        uiPalette = pal
        val accentTitle = SahlDesignComponents.accentOf(pal)
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)
        sectionEntries.clear()

        // Sticky top app bar (sculpted back squircle + "Settings" + live readiness badge)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(pal.cardSurface)
            elevation = dp(this@SettingsActivity, 4f).toFloat()
        }
        val backBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(accentTitle)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val p = dp(this@SettingsActivity, 8f)
            setPadding(p, p, p, p)
            background = roundedDrawable(pal.innerBg, 13f, this@SettingsActivity, pal.hairline, 1f)
            contentDescription = getString(R.string.settings_back)
            attachSahlPressSpring()
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(this, 40f), dp(this, 40f)).apply {
            marginStart = dp(this@SettingsActivity, 14f)
            marginEnd = dp(this@SettingsActivity, 12f)
            topMargin = dp(this@SettingsActivity, 9f)
            bottomMargin = dp(this@SettingsActivity, 9f)
        })
        topBar.addView(TextView(this).apply {
            text = getString(R.string.settings_header)
            setTextColor(pal.textPrimary)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val topReadyBadge = SahlDesignComponents.createStatusPill(
            context = this,
            label = "",
            fgColor = accentTitle,
            bgColor = SahlDesignComponents.badgeFillOf(pal),
            strokeColor = SahlDesignComponents.badgeStrokeOf(pal)
        ).apply {
            visibility = View.GONE
            attachSahlPressSpring()
        }
        tvTopBarReadyBadge = topReadyBadge
        topBar.addView(topReadyBadge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(this@SettingsActivity, 14f) })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(pal.innerBg)
            isFillViewport = true
            clipToPadding = false
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 28f))
        }
        scroll.addView(col)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.innerBg)
            addView(topBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(View(this@SettingsActivity).apply {
                setBackgroundColor(pal.hairline)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(this@SettingsActivity, 1f).coerceAtLeast(1)
            ))
            addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }

        fun card(
            title: String?,
            strokeColor: Int = pal.hairline,
            @DrawableRes titleIconRes: Int? = null,
            build: LinearLayout.() -> Unit
        ): MaterialCardView {
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f))
                if (title != null) {
                    if (titleIconRes != null) {
                        addView(LinearLayout(this@SettingsActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, 0, 0, dp(this@SettingsActivity, 10f))
                            addView(
                                SahlDesignComponents.createIconBadge(this@SettingsActivity, pal, titleIconRes, sizeDp = 28f, iconPadDp = 6f),
                                LinearLayout.LayoutParams(dp(this@SettingsActivity, 28f), dp(this@SettingsActivity, 28f)).apply {
                                    marginEnd = dp(this@SettingsActivity, 9f)
                                }
                            )
                            addView(TextView(this@SettingsActivity).apply {
                                text = title
                                setTextColor(accentTitle)
                                textSize = 15f
                                setTypeface(typeface, Typeface.BOLD)
                                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        })
                    } else {
                        addView(TextView(this@SettingsActivity).apply {
                            text = title
                            setTextColor(accentTitle)
                            textSize = 15f
                            setTypeface(typeface, Typeface.BOLD)
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            setPadding(0, 0, 0, dp(this@SettingsActivity, 10f))
                        })
                    }
                }
                build()
            }
            return MaterialCardView(this).apply {
                setCardBackgroundColor(pal.cardSurface)
                radius = dp(this@SettingsActivity, 18f).toFloat()
                this.strokeColor = strokeColor
                strokeWidth = dp(this@SettingsActivity, 1f)
                cardElevation = dp(this@SettingsActivity, 2f).toFloat()
                addView(inner)
            }
        }
        var activeSectionBody: LinearLayout? = null
        var activeSectionEntry: SettingsSectionEntry? = null
        fun collectSearchTokens(v: View, out: MutableList<String>) {
            when (v) {
                is TextView -> {
                    val t = v.text?.toString()?.trim().orEmpty()
                    if (t.isNotEmpty()) out.add(t.lowercase(Locale.getDefault()))
                }
                is android.view.ViewGroup -> {
                    for (i in 0 until v.childCount) collectSearchTokens(v.getChildAt(i), out)
                }
            }
        }
        fun addCard(c: View) {
            val target = activeSectionBody ?: col
            activeSectionEntry?.let { entry -> collectSearchTokens(c, entry.searchTokens) }
            target.addView(c, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, if (target === col) 12f else 9f) })
        }
        fun setSectionExpanded(entry: SettingsSectionEntry, open: Boolean, animate: Boolean = true) {
            if (animate) runCatching { TransitionManager.beginDelayedTransition(col) }
            entry.body.visibility = if (open) View.VISIBLE else View.GONE
            entry.chevron.animate().rotation(if (open) 180f else 0f).setDuration(180L).start()
        }
        fun jumpToSection(sectionKey: SettingsAccordionPolicy.Section) {
            val entry = sectionEntries[sectionKey] ?: return
            setSectionExpanded(entry, open = true, animate = true)
            scroll.post {
                scroll.smoothScrollTo(0, (entry.container.top - dp(this@SettingsActivity, 8f)).coerceAtLeast(0))
            }
        }
        fun beginSection(
            key: SettingsAccordionPolicy.Section,
            title: String,
            @DrawableRes iconRes: Int,
            initialSummary: String,
            expanded: Boolean
        ): LinearLayout {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (expanded) View.VISIBLE else View.GONE
            }
            val chevron = ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_down)
                imageTintList = ColorStateList.valueOf(pal.textSecondary)
                rotation = if (expanded) 180f else 0f
            }
            val summaryTv = TextView(this).apply {
                text = initialSummary
                setTextColor(pal.textSecondary)
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                visibility = if (initialSummary.isNotBlank()) View.VISIBLE else View.GONE
                setPadding(0, dp(this@SettingsActivity, 2f), 0, 0)
            }
            val header = MaterialCardView(this).apply {
                setCardBackgroundColor(pal.cardSurface)
                radius = dp(this@SettingsActivity, 17f).toFloat()
                strokeColor = if (expanded) {
                    if (pal.isDark) 0x55E2C25B else 0x440B5D4B
                } else pal.hairline
                strokeWidth = dp(this@SettingsActivity, 1f)
                cardElevation = dp(this@SettingsActivity, 1.5f).toFloat()
                isClickable = true
                isFocusable = true
                contentDescription = title
                attachSahlPressSpring()
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(this@SettingsActivity, 60f)
                    setPadding(dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 10f), dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 10f))
                    addView(
                        SahlDesignComponents.createIconBadge(this@SettingsActivity, pal, iconRes, sizeDp = 36f, iconPadDp = 8f),
                        LinearLayout.LayoutParams(dp(this@SettingsActivity, 36f), dp(this@SettingsActivity, 36f)).apply {
                            marginEnd = dp(this@SettingsActivity, 12f)
                        }
                    )
                    addView(LinearLayout(this@SettingsActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(this@SettingsActivity).apply {
                            text = title
                            setTextColor(pal.textPrimary)
                            textSize = 15.5f
                            setTypeface(typeface, Typeface.BOLD)
                            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        })
                        addView(summaryTv)
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(this@SettingsActivity, 8f)
                    })
                    addView(chevron, LinearLayout.LayoutParams(dp(this@SettingsActivity, 20f), dp(this@SettingsActivity, 20f)))
                })
            }
            val section = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(header, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(this@SettingsActivity, 9f) })
                addView(body)
            }
            val entry = SettingsSectionEntry(
                key = key,
                container = section,
                body = body,
                chevron = chevron,
                summaryView = summaryTv,
                defaultExpanded = expanded,
                searchTokens = mutableListOf(title.lowercase(Locale.getDefault()), initialSummary.lowercase(Locale.getDefault()))
            )
            header.setOnClickListener {
                val opening = body.visibility != View.VISIBLE
                header.strokeColor = if (opening) {
                    if (pal.isDark) 0x55E2C25B else 0x440B5D4B
                } else pal.hairline
                setSectionExpanded(entry, opening, animate = true)
            }
            sectionEntries[key] = entry
            col.addView(section, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 12f) })
            activeSectionBody = body
            activeSectionEntry = entry
            return body
        }
        fun navToggleRow(
            iconRes: Int,
            label: String,
            subtitle: String?,
            checked: Boolean,
            onChange: (Boolean) -> Unit
        ): View = SahlDesignComponents.createToggleRow(
            context = this@SettingsActivity,
            pal = pal,
            iconRes = iconRes,
            label = label,
            subtitle = subtitle,
            checked = checked,
            onChange = onChange
        )

        fun themeModeLabel(mode: MapsPrefs.MapThemeMode): String = when (mode) {
            MapsPrefs.MapThemeMode.AUTO -> getString(R.string.theme_auto)
            MapsPrefs.MapThemeMode.DAY -> getString(R.string.theme_daylight_cream)
            MapsPrefs.MapThemeMode.NIGHT -> getString(R.string.theme_doha_dusk)
        }
        fun contrastLabel(c: MapsPrefs.DarkMapContrast): String = when (c) {
            MapsPrefs.DarkMapContrast.DEEP_NIGHT -> getString(R.string.dark_contrast_deep_night)
            MapsPrefs.DarkMapContrast.BALANCED -> getString(R.string.dark_contrast_balanced)
            MapsPrefs.DarkMapContrast.HIGH_CONTRAST -> getString(R.string.dark_contrast_high_contrast)
        }
        fun appearanceSummaryText(): String =
            "${themeModeLabel(prefs.mapThemeMode)} · ${getString(prefs.vehiclePuckStyle.labelRes)}"
        fun navigationSummaryText(): String {
            val parts = buildList {
                if (prefs.voiceEnabled) add(getString(R.string.settings_voice_label).substringBefore(" ("))
                if (prefs.showTraffic) add(getString(R.string.car_traffic_action))
                if (prefs.prayerEtaEnabled) add(getString(R.string.settings_prayer_section))
            }
            return if (parts.isEmpty()) getString(R.string.settings_toggle_off) else parts.joinToString(" · ")
        }
        fun mapsEngineSummaryText(): String {
            val mapName = when (prefs.mapBaseEngine) {
                MapsPrefs.MapBaseEngine.OPEN_FREE_MAP -> "OpenFreeMap"
                MapsPrefs.MapBaseEngine.TOMTOM_MAPS -> "TomTom"
                MapsPrefs.MapBaseEngine.SATELLITE_HYBRID -> getString(R.string.map_engine_satellite)
            }
            val routeName = if (prefs.routingEngine == MapsPrefs.RoutingEngine.TOMTOM_ROUTING) "TomTom" else "Google"
            return "$mapName · $routeName"
        }

        // Flagship Sahl Maps Brand Hero Card (Gradient Emerald-Obsidian / Warm Alabaster + Live Status Pills)
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SahlDesignComponents.heroCardBackground(this@SettingsActivity, pal)
            elevation = dp(this@SettingsActivity, 3f).toFloat()
            setPadding(dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f))

            val headerRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iconFrame = ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                background = emeraldGradientDrawable(16f, this@SettingsActivity, pal.gold, 1.3f)
                val p = dp(this@SettingsActivity, 3f)
                setPadding(p, p, p, p)
            }
            headerRow.addView(iconFrame, LinearLayout.LayoutParams(dp(this@SettingsActivity, 54f), dp(this@SettingsActivity, 54f)).apply {
                marginEnd = dp(this@SettingsActivity, 14f)
            })
            val titleCol = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                val nameRow = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                nameRow.addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.app_name)
                    setTextColor(pal.textPrimary)
                    textSize = 19f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                nameRow.addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.version_badge_fmt, BuildConfig.VERSION_NAME)
                    setTextColor(accentTitle)
                    textSize = 11f
                    setTypeface(typeface, Typeface.BOLD)
                    fontFeatureSettings = "tnum"
                    background = roundedDrawable(
                        SahlDesignComponents.badgeFillOf(pal),
                        999f,
                        this@SettingsActivity,
                        SahlDesignComponents.badgeStrokeOf(pal),
                        0.9f
                    )
                    setPadding(dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 2.5f), dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 2.5f))
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(this@SettingsActivity, 8f) })
                addView(nameRow)
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.settings_hero_tagline)
                    setTextColor(pal.textSecondary)
                    textSize = 12f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(this@SettingsActivity, 3f), 0, 0)
                })
            }
            headerRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(headerRow)

            // Live Hero Status Pills Row (Setup / Active Theme / Cloud Sync)
            val heroPillsRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val setupHeroPill = SahlDesignComponents.createStatusPill(
                context = this@SettingsActivity,
                label = getString(R.string.settings_setup_status_ready),
                fgColor = accentTitle,
                bgColor = SahlDesignComponents.badgeFillOf(pal),
                strokeColor = SahlDesignComponents.badgeStrokeOf(pal)
            ).apply {
                attachSahlPressSpring()
                setOnClickListener { jumpToSection(SettingsAccordionPolicy.Section.SETUP) }
            }
            tvHeroSetupPill = setupHeroPill

            val themeHeroPill = SahlDesignComponents.createStatusPill(
                context = this@SettingsActivity,
                label = themeModeLabel(prefs.mapThemeMode),
                fgColor = pal.textPrimary,
                bgColor = if (pal.isDark) 0x22FFFFFF else 0x120B5D4B,
                strokeColor = pal.hairline
            ).apply {
                attachSahlPressSpring()
                setOnClickListener { jumpToSection(SettingsAccordionPolicy.Section.APPEARANCE) }
            }
            tvHeroThemePill = themeHeroPill

            val cloudHeroPill = SahlDesignComponents.createStatusPill(
                context = this@SettingsActivity,
                label = getString(
                    if (cloudSync.isSignedIn) R.string.cloud_sync_status_synced else R.string.cloud_sync_status_offline
                ),
                fgColor = pal.textSecondary,
                bgColor = if (pal.isDark) 0x1EFFFFFF else 0x100B5D4B,
                strokeColor = pal.hairline
            ).apply {
                attachSahlPressSpring()
                setOnClickListener { jumpToSection(SettingsAccordionPolicy.Section.SETUP) }
            }
            tvHeroCloudPill = cloudHeroPill

            heroPillsRow.addView(setupHeroPill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(this@SettingsActivity, 7f) })
            heroPillsRow.addView(themeHeroPill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(this@SettingsActivity, 7f) })
            heroPillsRow.addView(cloudHeroPill)

            addView(HorizontalScrollView(this@SettingsActivity).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(this@SettingsActivity, 12f), 0, 0)
                addView(heroPillsRow)
            })
        }
        col.addView(heroCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@SettingsActivity, 12f) })

        // Instant Settings Search Bar Pill
        val searchClearBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = ColorStateList.valueOf(pal.textSecondary)
            background = null
            visibility = View.GONE
            contentDescription = getString(R.string.clear_search)
        }
        val searchEmptyView = TextView(this).apply {
            text = getString(R.string.settings_search_empty)
            setTextColor(pal.textSecondary)
            textSize = 13.5f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 28f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 24f))
        }
        val settingsSearchInput = EditText(this).apply {
            hint = getString(R.string.settings_search_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            textSize = 14f
            background = null
            setSingleLine()
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
        val searchCard = MaterialCardView(this).apply {
            setCardBackgroundColor(pal.cardSurface)
            radius = dp(this@SettingsActivity, 24f).toFloat()
            strokeColor = pal.hairline
            strokeWidth = dp(this@SettingsActivity, 1f)
            cardElevation = dp(this@SettingsActivity, 1f).toFloat()
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 3f), dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 3f))
                addView(ImageView(this@SettingsActivity).apply {
                    setImageResource(R.drawable.ic_search)
                    imageTintList = ColorStateList.valueOf(accentTitle)
                }, LinearLayout.LayoutParams(dp(this@SettingsActivity, 19f), dp(this@SettingsActivity, 19f)).apply {
                    marginEnd = dp(this@SettingsActivity, 10f)
                })
                addView(settingsSearchInput, LinearLayout.LayoutParams(0, dp(this@SettingsActivity, 40f), 1f))
                addView(searchClearBtn, LinearLayout.LayoutParams(dp(this@SettingsActivity, 34f), dp(this@SettingsActivity, 34f)))
            })
        }
        searchClearBtn.setOnClickListener { settingsSearchInput.setText("") }
        settingsSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString()?.trim()?.lowercase(Locale.getDefault()).orEmpty()
                searchClearBtn.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                var anyMatch = false
                sectionEntries.values.forEach { entry ->
                    if (query.isEmpty()) {
                        entry.container.visibility = View.VISIBLE
                        setSectionExpanded(entry, entry.defaultExpanded, animate = false)
                        anyMatch = true
                    } else {
                        val matched = entry.searchTokens.any { it.contains(query) }
                        entry.container.visibility = if (matched) View.VISIBLE else View.GONE
                        if (matched) {
                            setSectionExpanded(entry, true, animate = false)
                            anyMatch = true
                        }
                    }
                }
                searchEmptyView.visibility = if (!anyMatch && query.isNotEmpty()) View.VISIBLE else View.GONE
            }
        })
        col.addView(searchCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@SettingsActivity, 10f) })

        // Horizontal Quick-Jump Category Pills Strip
        val quickJumpRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val jumpItems = listOf(
            Triple(SettingsAccordionPolicy.Section.SETUP, R.drawable.ic_gps_signal, R.string.settings_jump_setup),
            Triple(SettingsAccordionPolicy.Section.APPEARANCE, R.drawable.ic_sahl_appearance, R.string.settings_jump_appearance),
            Triple(SettingsAccordionPolicy.Section.NAVIGATION, R.drawable.ic_nav_arrow, R.string.settings_jump_navigation),
            Triple(SettingsAccordionPolicy.Section.OFFLINE_AND_CAMERAS, R.drawable.ic_speed_camera, R.string.settings_jump_offline),
            Triple(SettingsAccordionPolicy.Section.MAPS_AND_SERVICES, R.drawable.ic_sahl_map_engine, R.string.settings_jump_maps),
            Triple(SettingsAccordionPolicy.Section.ANDROID_AUTO_AND_ADVANCED, R.drawable.ic_sahl_car, R.string.settings_jump_advanced),
            Triple(SettingsAccordionPolicy.Section.ABOUT_AND_UPDATES, R.drawable.ic_sahl_info, R.string.settings_jump_about)
        )
        jumpItems.forEachIndexed { idx, (secKey, iconRes, labelRes) ->
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(pal.cardSurface, 999f, this@SettingsActivity, pal.hairline, 1f)
                setPadding(dp(this@SettingsActivity, 11f), dp(this@SettingsActivity, 7f), dp(this@SettingsActivity, 13f), dp(this@SettingsActivity, 7f))
                isClickable = true
                isFocusable = true
                attachSahlPressSpring()
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    jumpToSection(secKey)
                }
                addView(ImageView(this@SettingsActivity).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(accentTitle)
                }, LinearLayout.LayoutParams(dp(this@SettingsActivity, 15f), dp(this@SettingsActivity, 15f)).apply {
                    marginEnd = dp(this@SettingsActivity, 6f)
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(labelRes)
                    setTextColor(pal.textPrimary)
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                })
            }
            quickJumpRow.addView(pill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx < jumpItems.lastIndex) marginEnd = dp(this@SettingsActivity, 7f)
            })
        }
        col.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(quickJumpRow)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@SettingsActivity, 14f) })

        col.addView(searchEmptyView)
        topReadyBadge.setOnClickListener { jumpToSection(SettingsAccordionPolicy.Section.SETUP) }

        val setupReadyAtOpen = runCatching {
            DeviceSetupEvaluator.inspectSystem(this, app.navEngine.isVoiceGuidanceReady()).allReady
        }.getOrDefault(false)
        beginSection(
            key = SettingsAccordionPolicy.Section.SETUP,
            title = getString(R.string.settings_group_setup),
            iconRes = R.drawable.ic_gps_signal,
            initialSummary = getString(if (setupReadyAtOpen) R.string.settings_setup_status_ready else R.string.settings_setup_status_enable),
            expanded = SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.SETUP, setupReadyAtOpen)
        )

        // Sahl-Styled Account & Cloud Sync Card (optional, offline-first)
        accountSyncCardContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        addCard(accountSyncCardContainer)
        renderAccountSyncCard()

        // Dedicated Device Setup & Permissions Card (auto-refreshes live in onResume)
        addCard(card(null, strokeColor = if (pal.isDark) 0x66E5BC54 else pal.hairline) {
            val headerRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
            }
            headerRow.addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_setup_title)
                setTextColor(accentTitle)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val summaryPill = TextView(this@SettingsActivity).apply {
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                fontFeatureSettings = "tnum"
                setPadding(
                    dp(this@SettingsActivity, 9f),
                    dp(this@SettingsActivity, 3f),
                    dp(this@SettingsActivity, 9f),
                    dp(this@SettingsActivity, 3f)
                )
            }
            tvSetupSummary = summaryPill
            headerRow.addView(summaryPill)
            addView(headerRow)

            fun buildSetupRow(
                iconRes: Int,
                titleRes: Int,
                onClick: () -> Unit,
                onLongClick: (() -> Boolean)? = null
            ): Pair<View, SetupRowViews> {
                val row = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(this@SettingsActivity, 54f)
                    setPadding(0, dp(this@SettingsActivity, 7f), 0, dp(this@SettingsActivity, 7f))
                    attachSahlPressSpring()
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        onClick()
                    }
                    if (onLongClick != null) {
                        setOnLongClickListener {
                            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            onLongClick()
                        }
                    }
                }
                val badge = ImageView(this@SettingsActivity).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(if (pal.isDark) pal.gold else pal.emerald)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    background = roundedDrawable(
                        fillColor = if (pal.isDark) 0x22E5BC54 else 0x140E4D3B,
                        radiusDp = 16f,
                        context = this@SettingsActivity,
                        strokeColor = pal.hairline,
                        strokeDp = 0.8f
                    )
                    val p = dp(this@SettingsActivity, 7f)
                    setPadding(p, p, p, p)
                }
                row.addView(badge, LinearLayout.LayoutParams(dp(this@SettingsActivity, 34f), dp(this@SettingsActivity, 34f)).apply {
                    marginEnd = dp(this@SettingsActivity, 12f)
                })

                val subtitleTv = TextView(this@SettingsActivity).apply {
                    setTextColor(pal.textSecondary)
                    textSize = 11.5f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(this@SettingsActivity, 1f), 0, 0)
                }
                val textCol = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@SettingsActivity).apply {
                        text = getString(titleRes)
                        setTextColor(pal.textPrimary)
                        textSize = 13.5f
                        setTypeface(typeface, Typeface.BOLD)
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                    addView(subtitleTv)
                }
                row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(this@SettingsActivity, 10f)
                })

                val statusPill = TextView(this@SettingsActivity).apply {
                    textSize = 11.5f
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    minWidth = dp(this@SettingsActivity, 68f)
                    setPadding(
                        dp(this@SettingsActivity, 10f),
                        dp(this@SettingsActivity, 5f),
                        dp(this@SettingsActivity, 10f),
                        dp(this@SettingsActivity, 5f)
                    )
                }
                row.addView(statusPill)
                return row to SetupRowViews(subtitle = subtitleTv, statusPill = statusPill)
            }

            val (gpsRowView, gpsViews) = buildSetupRow(
                iconRes = R.drawable.ic_gps_signal,
                titleRes = R.string.setup_gps_title,
                onClick = {
                    runCatching { startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                }
            )
            setupGpsRow = gpsViews

            val (locPermRowView, locPermViews) = buildSetupRow(
                iconRes = R.drawable.ic_pin,
                titleRes = R.string.setup_loc_perm_title,
                onClick = { handleLocationPermissionTap() }
            )
            setupLocPermRow = locPermViews

            val (notifRowView, notifViews) = buildSetupRow(
                iconRes = R.drawable.ic_notifications,
                titleRes = R.string.setup_notif_title,
                onClick = { handleNotificationsTap() }
            )
            setupNotifRow = notifViews

            val (batteryRowView, batteryViews) = buildSetupRow(
                iconRes = R.drawable.ic_battery_shield,
                titleRes = R.string.setup_battery_title,
                onClick = { openBatteryOptimizationSettings() }
            )
            setupBatteryRow = batteryViews

            val (ttsRowView, ttsViews) = buildSetupRow(
                iconRes = R.drawable.ic_voice,
                titleRes = R.string.setup_tts_title,
                onClick = { handleVoiceTtsTap(app) },
                onLongClick = {
                    openAndroidTtsSettings()
                    true
                }
            )
            setupTtsRow = ttsViews

            val setupRows = listOf(gpsRowView, locPermRowView, notifRowView, batteryRowView, ttsRowView)
            setupRows.forEachIndexed { idx, rowView ->
                addView(rowView)
                if (idx < setupRows.lastIndex) {
                    addView(buildHairlineDivider(this@SettingsActivity, pal, startMarginDp = 46f))
                }
            }
            refreshDeviceSetupCard()
        })

        beginSection(
            key = SettingsAccordionPolicy.Section.APPEARANCE,
            title = getString(R.string.settings_group_appearance),
            iconRes = R.drawable.ic_sahl_appearance,
            initialSummary = appearanceSummaryText(),
            expanded = SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.APPEARANCE, false)
        )

        // Visual Map Theme Swatch Cards with Live Stylized Mini-Map Previews + Instant Theme Switch
        addCard(card(getString(R.string.settings_theme_label), titleIconRes = R.drawable.ic_layers) {
            val themes = listOf(
                Triple(MapsPrefs.MapThemeMode.AUTO, SahlMapStyles.MapTheme.AUTO, getString(R.string.theme_auto)),
                Triple(MapsPrefs.MapThemeMode.DAY, SahlMapStyles.MapTheme.DAYLIGHT_CREAM, getString(R.string.theme_daylight_cream)),
                Triple(MapsPrefs.MapThemeMode.NIGHT, SahlMapStyles.MapTheme.DOHA_DUSK, getString(R.string.theme_doha_dusk))
            )
            val swatchRow = LinearLayout(this@SettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
            val cards = mutableListOf<Triple<MapsPrefs.MapThemeMode, MaterialCardView, TextView>>()

            fun refreshSwatches(active: MapsPrefs.MapThemeMode) {
                cards.forEach { (mode, cardView, labelView) ->
                    val sel = mode == active
                    cardView.setCardBackgroundColor(if (sel) pal.emerald else pal.innerBg)
                    cardView.strokeColor = if (sel) pal.gold else pal.hairline
                    cardView.strokeWidth = dp(this@SettingsActivity, if (sel) 2f else 1f)
                    labelView.setTextColor(if (sel) textDark else pal.textPrimary)
                    labelView.setTypeface(labelView.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                }
            }

            themes.forEachIndexed { idx, (mode, previewTheme, label) ->
                val labelView = TextView(this@SettingsActivity).apply {
                    text = label
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(this@SettingsActivity, 7f), 0, 0)
                }
                val swatchCard = MaterialCardView(this@SettingsActivity).apply {
                    radius = dp(this@SettingsActivity, 14f).toFloat()
                    cardElevation = 0f
                    attachSahlPressSpring()
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        val wasDark = SahlMapStyles.resolveIsDark(prefs.mapThemeMode, systemDark)
                        prefs.mapThemeMode = mode
                        refreshSwatches(mode)
                        tvHeroThemePill?.text = themeModeLabel(mode)
                        sectionEntries[SettingsAccordionPolicy.Section.APPEARANCE]?.summaryView?.text = appearanceSummaryText()
                        val nowDark = SahlMapStyles.resolveIsDark(mode, systemDark)
                        if (nowDark != wasDark) {
                            recreate()
                        }
                    }
                }
                swatchCard.addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 10f))
                    addView(
                        SahlMiniMapPreviewView(this@SettingsActivity, previewTheme, pal.hairline),
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this@SettingsActivity, 44f))
                    )
                    addView(labelView)
                })
                cards.add(Triple(mode, swatchCard, labelView))
                swatchRow.addView(swatchCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < themes.lastIndex) marginEnd = dp(this@SettingsActivity, 8f)
                })
            }
            refreshSwatches(prefs.mapThemeMode)
            addView(swatchRow)

            // Live Dark Mode Contrast Presets (Deep Night / Balanced / High-Contrast Sunglasses)
            addView(buildHairlineDivider(this@SettingsActivity, pal, startMarginDp = 0f).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.apply {
                    topMargin = dp(this@SettingsActivity, 14f)
                    bottomMargin = dp(this@SettingsActivity, 10f)
                }
            })
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_dark_contrast_label)
                setTextColor(pal.textPrimary)
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
            })

            val contrastPresets = listOf(
                MapsPrefs.DarkMapContrast.DEEP_NIGHT to getString(R.string.dark_contrast_deep_night),
                MapsPrefs.DarkMapContrast.BALANCED to getString(R.string.dark_contrast_balanced),
                MapsPrefs.DarkMapContrast.HIGH_CONTRAST to getString(R.string.dark_contrast_high_contrast)
            )
            val contrastRow = LinearLayout(this@SettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
            val contrastCards = mutableListOf<Triple<MapsPrefs.DarkMapContrast, MaterialCardView, TextView>>()

            fun refreshContrastCards(active: MapsPrefs.DarkMapContrast) {
                contrastCards.forEach { (preset, cardView, labelView) ->
                    val sel = preset == active
                    cardView.setCardBackgroundColor(if (sel) pal.emerald else pal.innerBg)
                    cardView.strokeColor = if (sel) pal.gold else pal.hairline
                    cardView.strokeWidth = dp(this@SettingsActivity, if (sel) 2f else 1f)
                    labelView.setTextColor(if (sel) textDark else pal.textPrimary)
                    labelView.setTypeface(labelView.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                }
            }

            contrastPresets.forEachIndexed { idx, (preset, label) ->
                val labelView = TextView(this@SettingsActivity).apply {
                    text = label
                    textSize = 11f
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setPadding(0, dp(this@SettingsActivity, 6f), 0, 0)
                }
                val presetCard = MaterialCardView(this@SettingsActivity).apply {
                    radius = dp(this@SettingsActivity, 14f).toFloat()
                    cardElevation = 0f
                    attachSahlPressSpring()
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        prefs.darkMapContrast = preset
                        refreshContrastCards(preset)
                    }
                }
                presetCard.addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(
                        dp(this@SettingsActivity, 8f),
                        dp(this@SettingsActivity, 8f),
                        dp(this@SettingsActivity, 8f),
                        dp(this@SettingsActivity, 10f)
                    )
                    addView(
                        SahlDarkContrastPreviewView(
                            context = this@SettingsActivity,
                            palette = SahlMapStyles.darkPaletteFor(preset),
                            strokeCol = pal.hairline
                        ),
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this@SettingsActivity, 38f))
                    )
                    addView(labelView)
                })
                contrastCards.add(Triple(preset, presetCard, labelView))
                contrastRow.addView(presetCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < contrastPresets.lastIndex) marginEnd = dp(this@SettingsActivity, 8f)
                })
            }
            refreshContrastCards(prefs.darkMapContrast)
            addView(contrastRow)
        })

        // Navigation Pointer card with live 3D vehicle / arrow thumbnail & scale pill in header
        addCard(card(null) {
            val pointerBody = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, dp(this@SettingsActivity, 10f), 0, 0)
            }
            val pointerChevron = ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_chevron_down)
                imageTintList = ColorStateList.valueOf(pal.textSecondary)
            }
            val pointerThumb = ImageView(this@SettingsActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(NavAvatarRenderer.renderVehiclePuck(prefs.vehiclePuckStyle))
                background = roundedDrawable(
                    fillColor = if (pal.isDark) 0xFF0A1B16.toInt() else 0xFFE6E1D5.toInt(),
                    radiusDp = 12f,
                    context = this@SettingsActivity,
                    strokeColor = SahlDesignComponents.badgeStrokeOf(pal),
                    strokeDp = 1f
                )
                val p = dp(this@SettingsActivity, 5f)
                setPadding(p, p, p, p)
            }
            val pointerSubtitle = TextView(this@SettingsActivity).apply {
                text = getString(
                    R.string.settings_pointer_pill_fmt,
                    getString(prefs.vehiclePuckStyle.labelRes),
                    round(prefs.puckSizeScale * 100f).toInt()
                )
                setTextColor(accentTitle)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            val pointerHeader = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(this@SettingsActivity, 52f)
                isClickable = true
                isFocusable = true
                contentDescription = getString(R.string.settings_nav_avatar_title)
                addView(pointerThumb, LinearLayout.LayoutParams(dp(this@SettingsActivity, 44f), dp(this@SettingsActivity, 44f)).apply {
                    marginEnd = dp(this@SettingsActivity, 12f)
                })
                addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@SettingsActivity).apply {
                        text = getString(R.string.settings_nav_avatar_title)
                        setTextColor(pal.textPrimary)
                        textSize = 14.5f
                        setTypeface(typeface, Typeface.BOLD)
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                    addView(pointerSubtitle)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(this@SettingsActivity, 8f)
                })
                addView(pointerChevron, LinearLayout.LayoutParams(dp(this@SettingsActivity, 20f), dp(this@SettingsActivity, 20f)))
                setOnClickListener {
                    val opening = pointerBody.visibility != View.VISIBLE
                    runCatching { TransitionManager.beginDelayedTransition(col) }
                    pointerBody.visibility = if (opening) View.VISIBLE else View.GONE
                    pointerChevron.animate().rotation(if (opening) 180f else 0f).setDuration(180L).start()
                }
            }
            addView(pointerHeader)
            addView(pointerBody)
            pointerBody.addView(
                NavAvatarPickerUi.buildVehiclePuckPickerContent(
                    context = this@SettingsActivity,
                    pal = pal,
                    initialPuckStyle = prefs.vehiclePuckStyle,
                    initialSizeScale = prefs.puckSizeScale,
                    onSizeScaleChanged = { scale ->
                        prefs.puckSizeScale = scale
                        pointerSubtitle.text = getString(
                            R.string.settings_pointer_pill_fmt,
                            getString(prefs.vehiclePuckStyle.labelRes),
                            round(scale * 100f).toInt()
                        )
                    }
                ) { puckStyle ->
                    prefs.vehiclePuckStyle = puckStyle
                    prefs.navAvatarStyle = puckStyle.toNavAvatarStyle()
                    prefs.navAvatarColor = puckStyle.toNavAvatarColor()
                    pointerThumb.setImageBitmap(NavAvatarRenderer.renderVehiclePuck(puckStyle))
                    pointerSubtitle.text = getString(
                        R.string.settings_pointer_pill_fmt,
                        getString(puckStyle.labelRes),
                        round(prefs.puckSizeScale * 100f).toInt()
                    )
                    sectionEntries[SettingsAccordionPolicy.Section.APPEARANCE]?.summaryView?.text = appearanceSummaryText()
                }
            )
        })

        // Unified Segmented Pill Selector for Map Road Labels Language
        addCard(card(getString(R.string.settings_label_lang), titleIconRes = R.drawable.ic_globe) {
            val langs = listOf(
                MapsPrefs.LabelLanguage.AUTO to getString(R.string.label_lang_auto),
                MapsPrefs.LabelLanguage.ARABIC to getString(R.string.label_lang_ar),
                MapsPrefs.LabelLanguage.ENGLISH to getString(R.string.label_lang_en),
                MapsPrefs.LabelLanguage.BILINGUAL to getString(R.string.label_lang_bilingual)
            )
            val segTrack = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                background = roundedDrawable(pal.innerBg, 14f, this@SettingsActivity, pal.hairline, 1f)
                val p = dp(this@SettingsActivity, 4f)
                setPadding(p, p, p, p)
            }
            val pillTexts = mutableListOf<Pair<MapsPrefs.LabelLanguage, TextView>>()

            fun refreshLangPills(active: MapsPrefs.LabelLanguage) {
                pillTexts.forEach { (lang, tv) ->
                    val sel = lang == active
                    tv.background = if (sel) emeraldGradientDrawable(10f, this@SettingsActivity, 0x44D8B46A, 0.8f) else null
                    tv.setTextColor(if (sel) textDark else pal.textSecondary)
                    tv.setTypeface(tv.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                }
            }

            langs.forEach { (lang, label) ->
                val tv = TextView(this@SettingsActivity).apply {
                    text = label
                    textSize = 12f
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setPadding(dp(this@SettingsActivity, 6f), dp(this@SettingsActivity, 9f), dp(this@SettingsActivity, 6f), dp(this@SettingsActivity, 9f))
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        prefs.labelLanguage = lang
                        refreshLangPills(lang)
                    }
                }
                pillTexts.add(lang to tv)
                segTrack.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            refreshLangPills(prefs.labelLanguage)
            addView(segTrack)
        })

        beginSection(
            key = SettingsAccordionPolicy.Section.NAVIGATION,
            title = getString(R.string.settings_group_navigation),
            iconRes = R.drawable.ic_nav_arrow,
            initialSummary = navigationSummaryText(),
            expanded = SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.NAVIGATION, false)
        )

        // Navigation toggles with bespoke dedicated Sahl icons, subtitles, and hairline dividers
        val navEngine = (application as com.sahl.maps.SahlMapsApp).navEngine
        fun refreshNavSummary() {
            sectionEntries[SettingsAccordionPolicy.Section.NAVIGATION]?.summaryView?.text = navigationSummaryText()
        }
        addCard(card(getString(R.string.settings_section_navigation), titleIconRes = R.drawable.ic_nav_arrow) {
            val navToggles = listOf(
                navToggleRow(R.drawable.ic_traffic, getString(R.string.settings_traffic_label), null, prefs.showTraffic) { navEngine.setTrafficVisible(it); refreshNavSummary() },
                navToggleRow(R.drawable.ic_voice, getString(R.string.settings_voice_label), null, prefs.voiceEnabled) { navEngine.setVoiceMuted(!it); refreshNavSummary() },
                navToggleRow(R.drawable.ic_speed_camera, getString(R.string.settings_speed_alerts), null, prefs.speedAlertsEnabled) { prefs.speedAlertsEnabled = it },
                navToggleRow(R.drawable.ic_sahl_car, getString(R.string.settings_aa_always_dark), getString(R.string.settings_aa_always_dark_sub), prefs.alwaysDarkOnCar) { prefs.alwaysDarkOnCar = it },
                navToggleRow(R.drawable.ic_nav_arrow, getString(R.string.settings_high_fps_motion), getString(R.string.settings_high_fps_motion_sub), prefs.highFrameRateMotion) { prefs.highFrameRateMotion = it },
                navToggleRow(R.drawable.ic_sahl_car, getString(R.string.settings_pause_phone_map_on_car), getString(R.string.settings_pause_phone_map_on_car_sub), prefs.pausePhoneMapOnCar) { prefs.pausePhoneMapOnCar = it },
                navToggleRow(R.drawable.ic_parking, getString(R.string.settings_auto_save_parking), getString(R.string.settings_auto_save_parking_sub), prefs.autoSaveParkingOnCarDisconnect) { prefs.autoSaveParkingOnCarDisconnect = it },
                navToggleRow(R.drawable.ic_sahl_toll, getString(R.string.settings_avoid_tolls), null, prefs.avoidTolls) {
                    prefs.avoidTolls = it
                    navEngine.recalculatePreviewIfActive()
                },
                navToggleRow(R.drawable.ic_sahl_highway, getString(R.string.settings_avoid_highways), null, prefs.avoidHighways) {
                    prefs.avoidHighways = it
                    navEngine.recalculatePreviewIfActive()
                },
                navToggleRow(R.drawable.ic_sahl_ferry, getString(R.string.settings_avoid_ferries), null, prefs.avoidFerries) {
                    prefs.avoidFerries = it
                    navEngine.recalculatePreviewIfActive()
                },
                navToggleRow(R.drawable.ic_roadwork, getString(R.string.avoid_unpaved), null, prefs.avoidUnpaved) {
                    prefs.avoidUnpaved = it
                    navEngine.recalculatePreviewIfActive()
                }
            )
            navToggles.forEachIndexed { idx, row ->
                addView(row)
                if (idx < navToggles.lastIndex) addView(buildHairlineDivider(this@SettingsActivity, pal, startMarginDp = 46f))
            }
            addView(buildHairlineDivider(this@SettingsActivity, pal, startMarginDp = 12f))
            addView(MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.clear_history)
                setTextColor(accentTitle)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    (application as com.sahl.maps.SahlMapsApp).savedPlaces.clearRecents()
                    Toast.makeText(this@SettingsActivity, R.string.history_cleared, Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(this@SettingsActivity, 10f)
            })
            addView(MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.saved_places_export_btn)
                setIconResource(R.drawable.ic_share)
                iconTint = ColorStateList.valueOf(accentTitle)
                setTextColor(accentTitle)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    val json = (application as com.sahl.maps.SahlMapsApp).savedPlaces.exportAllSavedPlacesJson()
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_SUBJECT, "sahl_saved_places.json")
                        putExtra(Intent.EXTRA_TEXT, json)
                    }
                    startActivity(Intent.createChooser(shareIntent, getString(R.string.saved_places_export_btn)))
                    Toast.makeText(this@SettingsActivity, R.string.saved_places_export_done, Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(this@SettingsActivity, 8f)
            })
        })

        // Sahl Signature Consolidated Card: Prayer-Aware Guidance + Gentle Remembrance
        addCard(card(
            title = getString(R.string.settings_spiritual_section),
            strokeColor = if (pal.isDark) 0x55E2C25B else 0x380B5D4B,
            titleIconRes = R.drawable.ic_mosque
        ) {
            addView(navToggleRow(
                R.drawable.ic_mosque,
                getString(R.string.settings_prayer_eta_label),
                getString(R.string.settings_prayer_eta_sub),
                prefs.prayerEtaEnabled
            ) { prefs.prayerEtaEnabled = it; refreshNavSummary() })
            addView(buildHairlineDivider(this@SettingsActivity, pal, startMarginDp = 46f))
            addView(navToggleRow(
                R.drawable.ic_sahl_crescent,
                getString(R.string.settings_remembrance_label),
                getString(R.string.settings_remembrance_sub),
                prefs.gentleRemembranceEnabled
            ) { prefs.gentleRemembranceEnabled = it })
        })

        addCard(card(getString(R.string.settings_speed_bumps_section), titleIconRes = R.drawable.ic_speed_bump) {
            addView(navToggleRow(
                R.drawable.ic_speed_bump,
                getString(R.string.settings_speed_bumps_label),
                getString(R.string.settings_speed_bumps_sub),
                prefs.speedBumpsEnabled
            ) { prefs.speedBumpsEnabled = it })
            val bumpsStore = (application as com.sahl.maps.SahlMapsApp).savedBumps
            val tvBumpsCount = TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_saved_bumps_count_fmt, bumpsStore.count())
                setTextColor(pal.textSecondary)
                textSize = 12f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@SettingsActivity, 10f), 0, dp(this@SettingsActivity, 6f))
            }
            addView(tvBumpsCount)
            addView(MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_clear_saved_bumps)
                setTextColor(accentTitle)
                strokeColor = ColorStateList.valueOf(pal.hairline)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    bumpsStore.clearAll()
                    tvBumpsCount.text = getString(R.string.settings_saved_bumps_count_fmt, 0)
                    Toast.makeText(this@SettingsActivity, R.string.saved_bumps_cleared, Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        })

        beginSection(
            key = SettingsAccordionPolicy.Section.OFFLINE_AND_CAMERAS,
            title = getString(R.string.settings_group_offline),
            iconRes = R.drawable.ic_speed_camera,
            initialSummary = getString(
                R.string.settings_offline_summary_fmt,
                java.text.NumberFormat.getIntegerInstance(Locale.getDefault()).format(app.cameraStore.getStats().totalActive)
            ),
            expanded = SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.OFFLINE_AND_CAMERAS, false)
        )

        // Offline Maps Card
        val offlineCard = card(getString(R.string.offline_title), titleIconRes = R.drawable.ic_download) {
            tvOfflineStatus = TextView(this@SettingsActivity).apply {
                text = ""
                setTextColor(pal.textSecondary)
                textSize = 12f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@SettingsActivity, 6f))
            }
            addView(tvOfflineStatus)
            offlineProgressBar = ProgressBar(this@SettingsActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
                progressTintList = ColorStateList.valueOf(pal.gold)
                visibility = View.GONE
            }
            addView(offlineProgressBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 8f) })

            btnDownloadOffline = MaterialButton(this@SettingsActivity).apply {
                text = getString(R.string.offline_download_btn)
                setIconResource(R.drawable.ic_download)
                iconTint = ColorStateList.valueOf(pal.gold)
                backgroundTintList = null
                background = emeraldGradientDrawable(14f, this@SettingsActivity, 0x55D8B46A, 1f)
                setTextColor(textDark)
                cornerRadius = dp(this@SettingsActivity, 14f)
            }
            btnCancelOffline = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.offline_cancel_download)
                setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.sahl_traffic_red))
                strokeColor = ColorStateList.valueOf(pal.stroke)
                cornerRadius = dp(this@SettingsActivity, 14f)
                visibility = View.GONE
            }

            btnDownloadOffline.setOnClickListener {
                val center = app.navEngine.state.value.displayLocation
                val stamp = SimpleDateFormat("dd MMM HH:mm", Formatters.appLocale(this@SettingsActivity)).format(Date())
                val defaultName = getString(R.string.offline_default_area_fmt, stamp)
                promptOfflineName(defaultName, pal) { regionName ->
                    val uniqueName = OfflineRegionManager.resolveUniqueRegionName(
                        regionName,
                        loadedOfflineRegionNames
                    )
                    activeDownloadHandle?.cancel()
                    btnDownloadOffline.isEnabled = false
                    tvOfflineStatus.text = getString(R.string.offline_downloading_mb_fmt, 0, 0.0)
                    offlineProgressBar.progress = 0
                    offlineProgressBar.visibility = View.VISIBLE
                    btnCancelOffline.visibility = View.VISIBLE
                    activeDownloadHandle = OfflineRegionManager.downloadAround(
                        context = this@SettingsActivity,
                        name = uniqueName,
                        center = center,
                        onProgress = { pct, bytes ->
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                offlineProgressBar.progress = pct
                                tvOfflineStatus.text = getString(
                                    R.string.offline_downloading_mb_fmt,
                                    pct,
                                    OfflineRegionManager.bytesToMb(bytes)
                                )
                            }
                        },
                        onComplete = { ok, msg ->
                            runOnUiThread {
                                activeDownloadHandle = null
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                offlineProgressBar.visibility = View.GONE
                                btnCancelOffline.visibility = View.GONE
                                btnDownloadOffline.isEnabled = true
                                if (ok) {
                                    tvOfflineStatus.text = getString(R.string.offline_saved_fmt, msg)
                                } else if (msg.isNotBlank()) {
                                    tvOfflineStatus.text = msg
                                }
                                refreshOfflineList(pal.textPrimary, pal.textSecondary)
                            }
                        }
                    )
                }
            }
            btnCancelOffline.setOnClickListener {
                val handle = activeDownloadHandle ?: return@setOnClickListener
                activeDownloadHandle = null
                btnCancelOffline.isEnabled = false
                handle.cancel {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        offlineProgressBar.visibility = View.GONE
                        btnCancelOffline.visibility = View.GONE
                        btnCancelOffline.isEnabled = true
                        btnDownloadOffline.isEnabled = true
                        tvOfflineStatus.text = getString(R.string.offline_cancelled)
                        refreshOfflineList(pal.textPrimary, pal.textSecondary)
                    }
                }
            }

            addView(btnDownloadOffline)
            addView(btnCancelOffline, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(this@SettingsActivity, 8f) })

            offlineListContainer = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(this@SettingsActivity, 10f), 0, 0)
            }
            addView(offlineListContainer)
        }
        addCard(offlineCard)

        // Speed & Enforcement Cameras Card (Bundled Regional DB + Live OSM + Multi-Format Import + Diagnostics)
        val camerasCard = card(getString(R.string.settings_cameras_section), titleIconRes = R.drawable.ic_speed_camera) {
            val statusBox = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedDrawable(pal.innerBg, 12f, this@SettingsActivity, pal.hairline, 1f)
                setPadding(
                    dp(this@SettingsActivity, 12f),
                    dp(this@SettingsActivity, 10f),
                    dp(this@SettingsActivity, 12f),
                    dp(this@SettingsActivity, 10f)
                )
            }
            tvCameraTotal = TextView(this@SettingsActivity).apply {
                text = ""
                setTextColor(accentTitle)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            tvCameraStatus = TextView(this@SettingsActivity).apply {
                text = ""
                setTextColor(pal.textSecondary)
                textSize = 12f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@SettingsActivity, 4f), 0, 0)
            }
            statusBox.addView(tvCameraTotal)
            statusBox.addView(tvCameraStatus)
            addView(statusBox, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 10f) })

            // Customizable Speed Camera Icon Size Slider (60%..130% in 5% steps, default 75%)
            val camScaleBox = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedDrawable(pal.innerBg, 12f, this@SettingsActivity, pal.hairline, 1f)
                setPadding(
                    dp(this@SettingsActivity, 12f),
                    dp(this@SettingsActivity, 10f),
                    dp(this@SettingsActivity, 12f),
                    dp(this@SettingsActivity, 8f)
                )
            }
            var activeCamScale = prefs.cameraIconScale
            val camScaleHeader = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            camScaleHeader.addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_camera_icon_size_label)
                setTextColor(pal.textPrimary)
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val tvCamScalePct = TextView(this@SettingsActivity).apply {
                text = getString(R.string.percent_int_fmt, MapsPrefs.cameraIconScaleToPercent(activeCamScale))
                setTextColor(accentTitle)
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                fontFeatureSettings = "tnum"
            }
            camScaleHeader.addView(tvCamScalePct, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(this@SettingsActivity, 8f) })

            val btnResetCamScale = TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_reset_default)
                setTextColor(accentTitle)
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                background = roundedDrawable(
                    fillColor = if (pal.isDark) 0x22E5BC54 else 0x140E4D3B,
                    radiusDp = 10f,
                    context = this@SettingsActivity,
                    strokeColor = if (pal.isDark) 0x66E5BC54 else pal.hairline,
                    strokeDp = 0.8f
                )
                setPadding(
                    dp(this@SettingsActivity, 8f),
                    dp(this@SettingsActivity, 3f),
                    dp(this@SettingsActivity, 8f),
                    dp(this@SettingsActivity, 3f)
                )
            }
            fun syncResetBtnState(scale: Float) {
                val isDefault = abs(scale - MapsPrefs.DEFAULT_CAMERA_ICON_SCALE) < 0.005f
                btnResetCamScale.alpha = if (isDefault) 0.45f else 1.0f
                btnResetCamScale.isEnabled = !isDefault
            }
            camScaleHeader.addView(btnResetCamScale)
            camScaleBox.addView(camScaleHeader)

            camScaleBox.addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_camera_icon_size_sub)
                setTextColor(pal.textSecondary)
                textSize = 11.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@SettingsActivity, 3f), 0, dp(this@SettingsActivity, 4f))
            })

            val camPreviewIcon = ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_speed_camera)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = roundedDrawable(
                    fillColor = if (pal.isDark) 0x26F43F5E else 0x18F43F5E,
                    radiusDp = 12f,
                    context = this@SettingsActivity,
                    strokeColor = 0x66F43F5E,
                    strokeDp = 1f
                )
                val p = dp(this@SettingsActivity, 6f)
                setPadding(p, p, p, p)
                scaleX = activeCamScale
                scaleY = activeCamScale
            }
            val camPreviewRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(this@SettingsActivity, 6f), 0, dp(this@SettingsActivity, 2f))
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.settings_camera_preview_label)
                    setTextColor(pal.textSecondary)
                    textSize = 11.5f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val previewStage = FrameLayout(this@SettingsActivity).apply {
                    addView(camPreviewIcon, FrameLayout.LayoutParams(
                        dp(this@SettingsActivity, 34f),
                        dp(this@SettingsActivity, 34f),
                        Gravity.CENTER
                    ))
                }
                addView(previewStage, LinearLayout.LayoutParams(dp(this@SettingsActivity, 52f), dp(this@SettingsActivity, 46f)))
            }
            camScaleBox.addView(camPreviewRow)

            val maxSteps = round((MapsPrefs.MAX_CAMERA_ICON_SCALE - MapsPrefs.MIN_CAMERA_ICON_SCALE) / MapsPrefs.STEP_CAMERA_ICON_SCALE).toInt()
            val defaultStep = round((MapsPrefs.DEFAULT_CAMERA_ICON_SCALE - MapsPrefs.MIN_CAMERA_ICON_SCALE) / MapsPrefs.STEP_CAMERA_ICON_SCALE).toInt()
            var sliderStep = round((activeCamScale - MapsPrefs.MIN_CAMERA_ICON_SCALE) / MapsPrefs.STEP_CAMERA_ICON_SCALE)
                .toInt().coerceIn(0, maxSteps)
            val camScaleSlider = object : View(this@SettingsActivity) {
                private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = dp(this@SettingsActivity, 4f).toFloat()
                }
                private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                init {
                    minimumHeight = dp(this@SettingsActivity, 48f)
                    setPadding(dp(this@SettingsActivity, 10f), 0, dp(this@SettingsActivity, 10f), 0)
                    isFocusable = true
                    isClickable = true
                    contentDescription = getString(R.string.settings_camera_icon_size_label)
                }
                fun setStep(step: Int, persist: Boolean) {
                    sliderStep = step.coerceIn(0, maxSteps)
                    val nextScale = MapsPrefs.clampCameraIconScale(
                        MapsPrefs.MIN_CAMERA_ICON_SCALE + sliderStep * MapsPrefs.STEP_CAMERA_ICON_SCALE
                    )
                    activeCamScale = nextScale
                    tvCamScalePct.text = getString(R.string.percent_int_fmt, MapsPrefs.cameraIconScaleToPercent(nextScale))
                    camPreviewIcon.scaleX = nextScale
                    camPreviewIcon.scaleY = nextScale
                    syncResetBtnState(nextScale)
                    if (persist) prefs.cameraIconScale = nextScale
                    invalidate()
                }
                private fun isRtlSlider(): Boolean = layoutDirection == View.LAYOUT_DIRECTION_RTL
                private fun updateFromX(x: Float) {
                    val left = paddingLeft.toFloat()
                    val right = (width - paddingRight).toFloat()
                    val rawFrac = if (right <= left) 0f else ((x - left) / (right - left)).coerceIn(0f, 1f)
                    val fraction = if (isRtlSlider()) 1f - rawFrac else rawFrac
                    setStep((fraction * maxSteps).roundToInt(), persist = true)
                }
                override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    info.className = android.widget.SeekBar::class.java.name
                    info.rangeInfo = android.view.accessibility.AccessibilityNodeInfo.RangeInfo.obtain(
                        android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                        0f,
                        maxSteps.toFloat(),
                        sliderStep.toFloat()
                    )
                    if (sliderStep < maxSteps) {
                        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                    }
                    if (sliderStep > 0) {
                        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                    }
                }
                override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                    return when (action) {
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                            setStep(sliderStep + 1, persist = true)
                            true
                        }
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                            setStep(sliderStep - 1, persist = true)
                            true
                        }
                        else -> super.performAccessibilityAction(action, arguments)
                    }
                }
                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    val left = paddingLeft.toFloat()
                    val right = (width - paddingRight).toFloat()
                    val centerY = height / 2f
                    val fraction = if (maxSteps == 0) 0f else sliderStep.toFloat() / maxSteps
                    val rtl = isRtlSlider()
                    val thumbX = if (rtl) right - (right - left) * fraction else left + (right - left) * fraction
                    trackPaint.color = pal.hairline
                    canvas.drawLine(left, centerY, right, centerY, trackPaint)
                    trackPaint.color = pal.gold
                    if (rtl) {
                        canvas.drawLine(thumbX, centerY, right, centerY, trackPaint)
                    } else {
                        canvas.drawLine(left, centerY, thumbX, centerY, trackPaint)
                    }
                    thumbPaint.color = pal.gold
                    canvas.drawCircle(thumbX, centerY, dp(this@SettingsActivity, 8f).toFloat(), thumbPaint)
                    thumbPaint.color = pal.cardSurface
                    canvas.drawCircle(thumbX, centerY, dp(this@SettingsActivity, 3f).toFloat(), thumbPaint)
                }
                override fun performClick(): Boolean {
                    super.performClick()
                    return true
                }
                override fun onTouchEvent(event: MotionEvent): Boolean {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            updateFromX(event.x)
                            return true
                        }
                        MotionEvent.ACTION_UP -> {
                            updateFromX(event.x)
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            performClick()
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return true
                        }
                    }
                    return true
                }
            }
            btnResetCamScale.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                camScaleSlider.setStep(defaultStep, persist = true)
            }
            syncResetBtnState(activeCamScale)
            camScaleBox.addView(camScaleSlider, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(camScaleBox, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 10f) })

            val btnTestVisibility = MaterialButton(this@SettingsActivity).apply {
                text = getString(R.string.settings_cameras_test_visibility)
                setIconResource(R.drawable.ic_speed_camera)
                iconTint = ColorStateList.valueOf(pal.gold)
                backgroundTintList = null
                background = emeraldGradientDrawable(14f, this@SettingsActivity, 0x55D8B46A, 1f)
                setTextColor(textDark)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    prefs.showSpeedCameras = true
                    val stats = app.cameraStore.reload()
                    refreshCameraStatus(app)
                    val nf = java.text.NumberFormat.getIntegerInstance(Locale.getDefault())
                    val importedTotal = stats.importedCount + stats.personalCount
                    Toast.makeText(
                        this@SettingsActivity,
                        getString(
                            R.string.settings_cameras_reloaded_fmt,
                            nf.format(stats.totalActive),
                            nf.format(stats.builtInCount),
                            nf.format(importedTotal)
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                    startActivity(Intent(this@SettingsActivity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.EXTRA_TEST_CAMERA_VISIBILITY, true)
                    })
                    finish()
                }
            }
            addView(btnTestVisibility)

            val btnRefreshCameras = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_cameras_refresh)
                setTextColor(accentTitle)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                cornerRadius = dp(this@SettingsActivity, 14f)
            }
            btnRefreshCameras.setOnClickListener {
                btnRefreshCameras.isEnabled = false
                tvCameraStatus.text = getString(R.string.settings_cameras_refreshing)
                val center = app.navEngine.state.value.displayLocation
                lifecycleScope.launch {
                    app.cameraStore.refreshRegionalOsmCameras(center)
                        .onSuccess { count ->
                            refreshCameraStatus(app)
                            Toast.makeText(
                                this@SettingsActivity,
                                resources.getQuantityString(R.plurals.settings_cameras_refreshed_fmt, count, count),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .onFailure { err ->
                            refreshCameraStatus(app)
                            val detail = err.message?.take(120).orEmpty()
                            val msg = if (detail.isNotBlank()) {
                                "${getString(R.string.settings_cameras_refresh_failed)} ($detail)"
                            } else {
                                getString(R.string.settings_cameras_refresh_failed)
                            }
                            Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    btnRefreshCameras.isEnabled = true
                }
            }
            addView(btnRefreshCameras, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(this@SettingsActivity, 8f) })

            val btnManageCameras = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_cameras_manage)
                setTextColor(accentTitle)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener { showManageCamerasDialog(app, pal) }
            }
            addView(btnManageCameras, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(this@SettingsActivity, 6f) })

            val ioRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnExport = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_cameras_export)
                setTextColor(pal.textPrimary)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                cornerRadius = dp(this@SettingsActivity, 14f)
                textSize = 12f
                setOnClickListener {
                    exportCamerasLauncher.launch("sahl_cameras_backup.json")
                }
            }
            val btnImport = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_cameras_import_csv_json)
                setTextColor(pal.textPrimary)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                cornerRadius = dp(this@SettingsActivity, 14f)
                textSize = 12f
                setOnClickListener {
                    importCamerasLauncher.launch(arrayOf("*/*"))
                }
            }
            ioRow.addView(btnExport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(this@SettingsActivity, 4f)
            })
            ioRow.addView(btnImport, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(this@SettingsActivity, 4f)
            })
            addView(ioRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(this@SettingsActivity, 6f) })

            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_cameras_formats_hint)
                setTextColor(pal.textSecondary)
                textSize = 11f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@SettingsActivity, 6f), 0, 0)
            })
        }
        addCard(camerasCard)
        refreshCameraStatus(app)

        beginSection(
            key = SettingsAccordionPolicy.Section.MAPS_AND_SERVICES,
            title = getString(R.string.settings_group_maps),
            iconRes = R.drawable.ic_sahl_map_engine,
            initialSummary = mapsEngineSummaryText(),
            expanded = SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.MAPS_AND_SERVICES, false)
        )

        // In-App Auto-Updater Card
        val updateStatus = TextView(this).apply {
            text = getString(R.string.update_up_to_date_fmt, BuildConfig.VERSION_NAME)
            setTextColor(pal.textSecondary)
            textSize = 12f
            setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
        }
        val updateBtn = MaterialButton(this).apply {
            text = getString(R.string.update_check_btn)
            setBackgroundColor(pal.emerald)
            setTextColor(textDark)
            cornerRadius = dp(this@SettingsActivity, 14f)
        }
        var pendingRelease: Updater.Release? = null
        updateBtn.setOnClickListener {
            val rel = pendingRelease
            if (rel != null) {
                Updater.downloadAndInstall(this, rel)
                return@setOnClickListener
            }
            updateStatus.text = getString(R.string.update_checking)
            lifecycleScope.launch {
                when (val result = withContext(Dispatchers.IO) { Updater.checkForUpdate() }) {
                    is Updater.CheckResult.UpdateAvailable -> {
                        pendingRelease = result.release
                        updateStatus.text = getString(R.string.update_available_fmt, result.release.name)
                        updateBtn.text = getString(R.string.update_now_btn)
                    }
                    is Updater.CheckResult.UpToDate -> {
                        pendingRelease = null
                        updateStatus.text = getString(R.string.update_up_to_date_fmt, BuildConfig.VERSION_NAME)
                        updateBtn.text = getString(R.string.update_check_btn)
                    }
                    is Updater.CheckResult.Failed -> {
                        pendingRelease = null
                        updateStatus.text = getString(R.string.update_check_failed_fmt, result.reason)
                        updateBtn.text = getString(R.string.update_check_btn)
                    }
                }
            }
        }
        val updateCard = card(null) {
            addView(updateStatus)
            addView(updateBtn)
        }

        // Sahl Union Family Card
        SahlUnionSection.buildCard(this, pal)?.let { unionView ->
            addCard(unionView)
        }

        // Navigation & Map Engines Card
        addCard(card(getString(R.string.settings_engines_title), titleIconRes = R.drawable.ic_sahl_map_engine) {
            val darkSurface = if (pal.isDark) Color.parseColor("#091E18") else pal.innerBg
            val selectedSurface = if (pal.isDark) Color.parseColor("#0E2A22") else 0x140B5D4B
            val goldAccent = if (pal.isDark) Color.parseColor("#E5BC54") else Color.parseColor("#0B5D4B")
            val emeraldBadgeBg = if (pal.isDark) Color.parseColor("#0B5D4B") else Color.parseColor("#0B5D4B")
            val badgeTextColor = Color.parseColor("#E5BC54")

            fun makeEngineRow(
                title: String,
                subtitle: String,
                recommended: Boolean,
                selected: Boolean,
                onSelect: () -> Unit
            ): Triple<LinearLayout, View, View> {
                val radioRing = View(this@SettingsActivity).apply {
                    background = roundedDrawable(
                        fillColor = if (selected) goldAccent else Color.TRANSPARENT,
                        radiusDp = 10f,
                        context = this@SettingsActivity,
                        strokeColor = if (selected) goldAccent else pal.textSecondary,
                        strokeDp = 1.8f
                    )
                }
                val radioInner = View(this@SettingsActivity).apply {
                    visibility = if (selected) View.VISIBLE else View.GONE
                    background = roundedDrawable(
                        fillColor = darkSurface,
                        radiusDp = 4f,
                        context = this@SettingsActivity,
                        strokeColor = Color.TRANSPARENT,
                        strokeDp = 0f
                    )
                }
                val row = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    val padH = dp(this@SettingsActivity, 12f)
                    val padV = dp(this@SettingsActivity, 10f)
                    setPadding(padH, padV, padH, padV)
                    background = roundedDrawable(
                        fillColor = if (selected) selectedSurface else darkSurface,
                        radiusDp = 12f,
                        context = this@SettingsActivity,
                        strokeColor = if (selected) goldAccent else pal.hairline,
                        strokeDp = if (selected) 1.6f else 1f
                    )
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSelect()
                    }
                }
                val radioFrame = android.widget.FrameLayout(this@SettingsActivity).apply {
                    addView(radioRing, android.widget.FrameLayout.LayoutParams(
                        dp(this@SettingsActivity, 18f), dp(this@SettingsActivity, 18f), Gravity.CENTER
                    ))
                    addView(radioInner, android.widget.FrameLayout.LayoutParams(
                        dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 8f), Gravity.CENTER
                    ))
                }
                row.addView(radioFrame, LinearLayout.LayoutParams(
                    dp(this@SettingsActivity, 22f), dp(this@SettingsActivity, 22f)
                ).apply { marginEnd = dp(this@SettingsActivity, 12f) })

                val textCol = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                }
                val titleRow = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val titleTv = TextView(this@SettingsActivity).apply {
                    text = title
                    setTextColor(pal.textPrimary)
                    textSize = 14f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }
                if (recommended) {
                    titleRow.addView(
                        titleTv,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    )
                    titleRow.addView(TextView(this@SettingsActivity).apply {
                        text = getString(R.string.engine_recommended_badge)
                        setTextColor(badgeTextColor)
                        textSize = 10.5f
                        maxLines = 1
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(
                            dp(this@SettingsActivity, 7f),
                            dp(this@SettingsActivity, 2f),
                            dp(this@SettingsActivity, 7f),
                            dp(this@SettingsActivity, 2f)
                        )
                        background = roundedDrawable(
                            fillColor = emeraldBadgeBg,
                            radiusDp = 8f,
                            context = this@SettingsActivity,
                            strokeColor = Color.TRANSPARENT,
                            strokeDp = 0f
                        )
                    }, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(this@SettingsActivity, 8f) })
                } else {
                    titleRow.addView(titleTv)
                }
                textCol.addView(titleRow)
                textCol.addView(TextView(this@SettingsActivity).apply {
                    text = subtitle
                    setTextColor(pal.textSecondary)
                    textSize = 11.5f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, dp(this@SettingsActivity, 2f), 0, 0)
                })
                row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                return Triple(row, radioRing, radioInner)
            }

            fun updateRowSelected(triple: Triple<LinearLayout, View, View>, selected: Boolean) {
                val (row, ring, inner) = triple
                row.background = roundedDrawable(
                    fillColor = if (selected) selectedSurface else darkSurface,
                    radiusDp = 12f,
                    context = this@SettingsActivity,
                    strokeColor = if (selected) goldAccent else pal.hairline,
                    strokeDp = if (selected) 1.6f else 1f
                )
                ring.background = roundedDrawable(
                    fillColor = if (selected) goldAccent else Color.TRANSPARENT,
                    radiusDp = 10f,
                    context = this@SettingsActivity,
                    strokeColor = if (selected) goldAccent else pal.textSecondary,
                    strokeDp = 1.8f
                )
                inner.visibility = if (selected) View.VISIBLE else View.GONE
            }

            // Group A: Map Base Style / Tiles Engine
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_map_engine_label)
                setTextColor(pal.textPrimary)
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
            })

            lateinit var ofmRow: Triple<LinearLayout, View, View>
            lateinit var ttMapRow: Triple<LinearLayout, View, View>
            lateinit var satMapRow: Triple<LinearLayout, View, View>
            val currentMapEngine = prefs.mapBaseEngine
            ofmRow = makeEngineRow(
                title = getString(R.string.engine_map_openfreemap_title),
                subtitle = getString(R.string.engine_map_openfreemap_sub),
                recommended = true,
                selected = currentMapEngine == MapsPrefs.MapBaseEngine.OPEN_FREE_MAP
            ) {
                prefs.mapBaseEngine = MapsPrefs.MapBaseEngine.OPEN_FREE_MAP
                updateRowSelected(ofmRow, true)
                updateRowSelected(ttMapRow, false)
                updateRowSelected(satMapRow, false)
                Toast.makeText(this@SettingsActivity, R.string.engine_map_applied, Toast.LENGTH_SHORT).show()
            }
            ttMapRow = makeEngineRow(
                title = getString(R.string.engine_map_tomtom_title),
                subtitle = getString(R.string.engine_map_tomtom_sub),
                recommended = false,
                selected = currentMapEngine == MapsPrefs.MapBaseEngine.TOMTOM_MAPS
            ) {
                prefs.mapBaseEngine = MapsPrefs.MapBaseEngine.TOMTOM_MAPS
                updateRowSelected(ofmRow, false)
                updateRowSelected(ttMapRow, true)
                updateRowSelected(satMapRow, false)
                val msg = if (prefs.tomtomApiKey.isBlank()) {
                    R.string.engine_map_tomtom_fallback_note
                } else {
                    R.string.engine_map_applied
                }
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_SHORT).show()
            }
            satMapRow = makeEngineRow(
                title = getString(R.string.map_engine_satellite),
                subtitle = getString(R.string.engine_map_openfreemap_sub),
                recommended = false,
                selected = currentMapEngine == MapsPrefs.MapBaseEngine.SATELLITE_HYBRID
            ) {
                prefs.mapBaseEngine = MapsPrefs.MapBaseEngine.SATELLITE_HYBRID
                updateRowSelected(ofmRow, false)
                updateRowSelected(ttMapRow, false)
                updateRowSelected(satMapRow, true)
                Toast.makeText(this@SettingsActivity, R.string.engine_map_applied, Toast.LENGTH_SHORT).show()
            }
            addView(ofmRow.first, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 8f) })
            addView(ttMapRow.first, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 8f) })
            addView(satMapRow.first, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            addView(buildHairlineDivider(this@SettingsActivity, pal).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.apply {
                    topMargin = dp(this@SettingsActivity, 14f)
                    bottomMargin = dp(this@SettingsActivity, 12f)
                }
            })

            // Group B: Routing Engine
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_routing_engine_label)
                setTextColor(pal.textPrimary)
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
            })

            lateinit var ttRouteRow: Triple<LinearLayout, View, View>
            lateinit var googleRouteRow: Triple<LinearLayout, View, View>
            val currentRoutingEngine = prefs.routingEngine
            ttRouteRow = makeEngineRow(
                title = getString(R.string.engine_routing_tomtom_title),
                subtitle = getString(R.string.engine_routing_tomtom_sub),
                recommended = true,
                selected = currentRoutingEngine == MapsPrefs.RoutingEngine.TOMTOM_ROUTING
            ) {
                prefs.routingEngine = MapsPrefs.RoutingEngine.TOMTOM_ROUTING
                updateRowSelected(ttRouteRow, true)
                updateRowSelected(googleRouteRow, false)
                Toast.makeText(this@SettingsActivity, R.string.engine_routing_applied, Toast.LENGTH_SHORT).show()
            }
            googleRouteRow = makeEngineRow(
                title = getString(R.string.engine_routing_google_title),
                subtitle = getString(R.string.engine_routing_google_sub),
                recommended = false,
                selected = currentRoutingEngine == MapsPrefs.RoutingEngine.GOOGLE_ROUTES
            ) {
                prefs.routingEngine = MapsPrefs.RoutingEngine.GOOGLE_ROUTES
                updateRowSelected(ttRouteRow, false)
                updateRowSelected(googleRouteRow, true)
                val msg = if (prefs.googlePlacesApiKey.isBlank()) {
                    R.string.engine_routing_google_missing_note
                } else {
                    R.string.engine_routing_applied
                }
                Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_SHORT).show()
            }
            addView(ttRouteRow.first, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 8f) })
            addView(googleRouteRow.first, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.engine_routing_google_helper)
                setTextColor(pal.textSecondary)
                textSize = 11.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@SettingsActivity, 10f), 0, 0)
            })

            addView(buildHairlineDivider(this@SettingsActivity, pal).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.apply {
                    topMargin = dp(this@SettingsActivity, 14f)
                    bottomMargin = dp(this@SettingsActivity, 12f)
                }
            })

            // Group C: Search Provider (Phone & Android Auto)
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_search_provider_label)
                setTextColor(pal.textPrimary)
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
            })

            val searchProviderRows = mutableListOf<Pair<MapsPrefs.SearchProvider, Triple<LinearLayout, View, View>>>()
            fun selectSearchProvider(selected: MapsPrefs.SearchProvider) {
                prefs.searchProvider = selected
                searchProviderRows.forEach { (providerOption, rowTriple) ->
                    updateRowSelected(rowTriple, providerOption == selected)
                }
                val toastRes = when {
                    selected == MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK && prefs.googlePlacesApiKey.isBlank() ->
                        R.string.search_provider_google_missing_note
                    selected == MapsPrefs.SearchProvider.TOMTOM_SEARCH && prefs.tomtomApiKey.isBlank() ->
                        R.string.search_provider_tomtom_missing_note
                    else -> R.string.search_provider_applied
                }
                Toast.makeText(this@SettingsActivity, toastRes, Toast.LENGTH_SHORT).show()
            }

            val currentSearchProvider = prefs.searchProvider
            val searchOptions = listOf(
                Triple(
                    MapsPrefs.SearchProvider.GOOGLE_AUTO_FALLBACK,
                    R.string.search_provider_google_title to R.string.search_provider_google_sub,
                    true
                ),
                Triple(
                    MapsPrefs.SearchProvider.TOMTOM_SEARCH,
                    R.string.search_provider_tomtom_title to R.string.search_provider_tomtom_sub,
                    false
                ),
                Triple(
                    MapsPrefs.SearchProvider.FREE_OSM,
                    R.string.search_provider_osm_title to R.string.search_provider_osm_sub,
                    false
                ),
                Triple(
                    MapsPrefs.SearchProvider.ALL_COMBINED,
                    R.string.search_provider_all_title to R.string.search_provider_all_sub,
                    false
                )
            )
            searchOptions.forEachIndexed { idx, (providerOption, stringsPair, isRecommended) ->
                val rowTriple = makeEngineRow(
                    title = getString(stringsPair.first),
                    subtitle = getString(stringsPair.second),
                    recommended = isRecommended,
                    selected = currentSearchProvider == providerOption
                ) {
                    selectSearchProvider(providerOption)
                }
                searchProviderRows.add(providerOption to rowTriple)
                addView(rowTriple.first, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx < searchOptions.lastIndex) bottomMargin = dp(this@SettingsActivity, 8f)
                })
            }
        })

        val hasCustomApiKey = prefs.customTomtomApiKey.isNotBlank() || prefs.googlePlacesApiKey.isNotBlank()
        beginSection(
            key = SettingsAccordionPolicy.Section.ANDROID_AUTO_AND_ADVANCED,
            title = getString(R.string.settings_group_auto_advanced),
            iconRes = R.drawable.ic_sahl_car,
            initialSummary = getString(if (hasCustomApiKey) R.string.settings_auto_summary_keys else R.string.settings_auto_summary_default),
            expanded = SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.ANDROID_AUTO_AND_ADVANCED, false)
        )

        // Android Auto Sideloading Guide Card
        addCard(card(getString(R.string.settings_auto_title), titleIconRes = R.drawable.ic_sahl_car) {
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_auto_help)
                setTextColor(pal.textSecondary)
                textSize = 13f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
        })

        // Data licenses are displayed in the final About & Updates accordion.
        val licensesCard = card(getString(R.string.settings_licenses_title), titleIconRes = R.drawable.ic_sahl_info) {
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_licenses_body)
                setTextColor(pal.textSecondary)
                textSize = 12f
                setLineSpacing(dp(this@SettingsActivity, 3f).toFloat(), 1.0f)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
        }

        // Advanced / TomTom API Key (never exposes bundled default key)
        val apiKeyEdit = EditText(this).apply {
            setText(prefs.customTomtomApiKey)
            hint = getString(R.string.settings_api_key_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            background = roundedDrawable(pal.innerBg, 12f, this@SettingsActivity, pal.stroke, 1f)
            setPadding(dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 12f))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            setSingleLine()
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }
        val advBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_api_key_label)
                setTextColor(pal.textPrimary)
                textSize = 13f
                setPadding(0, dp(this@SettingsActivity, 10f), 0, dp(this@SettingsActivity, 6f))
            })
            val keyRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            keyRow.addView(apiKeyEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val toggleBtn = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_key_show)
                setTextColor(accentTitle)
                cornerRadius = dp(this@SettingsActivity, 12f)
                var shown = false
                setOnClickListener {
                    shown = !shown
                    apiKeyEdit.transformationMethod =
                        if (shown) null else PasswordTransformationMethod.getInstance()
                    apiKeyEdit.setSelection(apiKeyEdit.text.length)
                    text = getString(if (shown) R.string.settings_key_hide else R.string.settings_key_show)
                }
            }
            keyRow.addView(toggleBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(this@SettingsActivity, 8f) })
            addView(keyRow)
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_api_key_help)
                setTextColor(pal.textSecondary)
                textSize = 12f
                setPadding(0, dp(this@SettingsActivity, 8f), 0, dp(this@SettingsActivity, 10f))
            })
            addView(MaterialButton(this@SettingsActivity).apply {
                text = getString(R.string.settings_key_save)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    prefs.tomtomApiKey = apiKeyEdit.text.toString().trim()
                    Toast.makeText(this@SettingsActivity, R.string.settings_key_saved, Toast.LENGTH_SHORT).show()
                }
            })
            addView(buildHairlineDivider(this@SettingsActivity, pal).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.apply {
                    topMargin = dp(this@SettingsActivity, 12f)
                    bottomMargin = dp(this@SettingsActivity, 12f)
                }
            })
            val googleKeyEdit = EditText(this@SettingsActivity).apply {
                setText(prefs.googlePlacesApiKey)
                hint = getString(R.string.settings_google_places_key_hint)
                setTextColor(pal.textPrimary)
                setHintTextColor(pal.textSecondary)
                background = roundedDrawable(pal.innerBg, 12f, this@SettingsActivity, pal.stroke, 1f)
                setPadding(dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 12f))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                transformationMethod = PasswordTransformationMethod.getInstance()
                setSingleLine()
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_google_places_key_label)
                setTextColor(pal.textPrimary)
                textSize = 13f
                setPadding(0, dp(this@SettingsActivity, 2f), 0, dp(this@SettingsActivity, 6f))
            })
            val googleKeyRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            googleKeyRow.addView(googleKeyEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val googleToggleBtn = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_key_show)
                setTextColor(accentTitle)
                cornerRadius = dp(this@SettingsActivity, 12f)
                var shown = false
                setOnClickListener {
                    shown = !shown
                    googleKeyEdit.transformationMethod =
                        if (shown) null else PasswordTransformationMethod.getInstance()
                    googleKeyEdit.setSelection(googleKeyEdit.text.length)
                    text = getString(if (shown) R.string.settings_key_hide else R.string.settings_key_show)
                }
            }
            googleKeyRow.addView(googleToggleBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(this@SettingsActivity, 8f) })
            addView(googleKeyRow)
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_google_places_key_help)
                setTextColor(pal.textSecondary)
                textSize = 12f
                setPadding(0, dp(this@SettingsActivity, 8f), 0, dp(this@SettingsActivity, 10f))
            })
            val googleStatusText = TextView(this@SettingsActivity).apply {
                visibility = View.GONE
                textSize = 12f
                setPadding(0, dp(this@SettingsActivity, 4f), 0, dp(this@SettingsActivity, 6f))
            }
            val googleBtnRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            googleBtnRow.addView(MaterialButton(this@SettingsActivity).apply {
                text = getString(R.string.settings_key_save)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    prefs.googlePlacesApiKey = googleKeyEdit.text.toString().trim()
                    FederatedSearchEngine.resetGlobalGooglePlacesCooldown()
                    googleStatusText.visibility = View.GONE
                    Toast.makeText(this@SettingsActivity, R.string.settings_google_key_saved, Toast.LENGTH_SHORT).show()
                }
            })
            val testGoogleKeyBtn = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_google_key_test)
                setTextColor(accentTitle)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    val key = googleKeyEdit.text.toString().trim()
                    FederatedSearchEngine.resetGlobalGooglePlacesCooldown()
                    isEnabled = false
                    text = getString(R.string.settings_google_key_testing)
                    googleStatusText.visibility = View.VISIBLE
                    googleStatusText.setTextColor(pal.textSecondary)
                    googleStatusText.text = getString(R.string.settings_google_key_testing)
                    lifecycleScope.launch {
                        val res = FederatedSearchEngine.testGooglePlacesKey(this@SettingsActivity, key)
                        isEnabled = true
                        text = getString(R.string.settings_google_key_test)
                        val msgRes = when (res.status) {
                            GooglePlacesDiagnosticStatus.OK -> R.string.google_places_status_ok
                            GooglePlacesDiagnosticStatus.INVALID_KEY -> R.string.google_places_status_401
                            GooglePlacesDiagnosticStatus.FORBIDDEN_OR_DISABLED -> R.string.google_places_status_403
                            GooglePlacesDiagnosticStatus.QUOTA_EXCEEDED -> R.string.google_places_status_429
                            GooglePlacesDiagnosticStatus.NETWORK_ERROR -> R.string.google_places_status_network
                            GooglePlacesDiagnosticStatus.UNKNOWN_ERROR -> R.string.google_places_status_unknown
                        }
                        val statusColor = if (res.isOk) pal.emerald else 0xFFD94A4A.toInt()
                        val displayMsg = if (res.isOk || res.status != GooglePlacesDiagnosticStatus.UNKNOWN_ERROR) {
                            getString(msgRes)
                        } else {
                            "${getString(msgRes)} (${res.httpCode ?: "?"})"
                        }
                        googleStatusText.setTextColor(statusColor)
                        googleStatusText.text = displayMsg
                        Toast.makeText(this@SettingsActivity, displayMsg, Toast.LENGTH_LONG).show()
                    }
                }
            }
            googleBtnRow.addView(testGoogleKeyBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(this@SettingsActivity, 8f) })
            addView(googleBtnRow)
            addView(googleStatusText)
            addView(buildHairlineDivider(this@SettingsActivity, pal).apply {
                (layoutParams as? LinearLayout.LayoutParams)?.apply {
                    topMargin = dp(this@SettingsActivity, 12f)
                    bottomMargin = dp(this@SettingsActivity, 12f)
                }
            })
            addView(MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.crash_report_title)
                setTextColor(accentTitle)
                strokeColor = ColorStateList.valueOf(pal.stroke)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    val log = CrashLogStore.readLastCrash(this@SettingsActivity)
                    if (log != null) {
                        CrashReportDialog.show(
                            activity = this@SettingsActivity,
                            palette = pal,
                            crashText = log,
                            markSeenOnDismiss = true
                        )
                    } else {
                        Toast.makeText(this@SettingsActivity, R.string.crash_report_empty, Toast.LENGTH_SHORT).show()
                    }
                }
            })
        }
        addCard(card(null) {
            val advChevron = ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_chevron_down)
                imageTintList = ColorStateList.valueOf(pal.textSecondary)
            }
            val headerRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(this@SettingsActivity, 44f)
                addView(
                    SahlDesignComponents.createIconBadge(this@SettingsActivity, pal, R.drawable.ic_sahl_key, sizeDp = 28f, iconPadDp = 6f),
                    LinearLayout.LayoutParams(dp(this@SettingsActivity, 28f), dp(this@SettingsActivity, 28f)).apply {
                        marginEnd = dp(this@SettingsActivity, 9f)
                    }
                )
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.settings_advanced_title)
                    setTextColor(accentTitle)
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(advChevron, LinearLayout.LayoutParams(dp(this@SettingsActivity, 20f), dp(this@SettingsActivity, 20f)))
                setOnClickListener {
                    val expanding = advBody.visibility == View.GONE
                    runCatching { TransitionManager.beginDelayedTransition(col) }
                    advBody.visibility = if (expanding) View.VISIBLE else View.GONE
                    advChevron.animate().rotation(if (expanding) 180f else 0f).setDuration(180L).start()
                }
            }
            addView(headerRow)
            addView(advBody)
        })

        beginSection(
            key = SettingsAccordionPolicy.Section.ABOUT_AND_UPDATES,
            title = getString(R.string.settings_group_about),
            iconRes = R.drawable.ic_sahl_info,
            initialSummary = getString(R.string.settings_version_fmt, BuildConfig.VERSION_NAME),
            expanded = SettingsAccordionPolicy.isExpandedOnOpen(SettingsAccordionPolicy.Section.ABOUT_AND_UPDATES, false)
        )
        addCard(licensesCard)
        addCard(updateCard)

        setContentView(root)
        refreshOfflineList(pal.textPrimary, pal.textSecondary)
    }


    override fun onStart() {
        super.onStart()
        cloudSync.addStateListener(cloudStateListener)
        renderAccountSyncCard()
    }

    override fun onStop() {
        cloudSync.removeStateListener(cloudStateListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        renderAccountSyncCard()
        refreshDeviceSetupCard()
        mainHandler.removeCallbacks(ttsRecheckRunnable)
        mainHandler.postDelayed(ttsRecheckRunnable, 800L)
    }


    override fun onPause() {
        mainHandler.removeCallbacks(ttsRecheckRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        takeoutImportJob?.cancel()
        takeoutImportJob = null
        mainHandler.removeCallbacks(ttsRecheckRunnable)
        activeDownloadHandle?.cancel()
        activeDownloadHandle = null
        super.onDestroy()
    }
}


/** Pure initial expansion rules shared with the Settings UI tests. */
object SettingsAccordionPolicy {
    enum class Section { SETUP, APPEARANCE, NAVIGATION, OFFLINE_AND_CAMERAS, MAPS_AND_SERVICES, ANDROID_AUTO_AND_ADVANCED, ABOUT_AND_UPDATES }
    fun isExpandedOnOpen(section: Section, setupAllReady: Boolean): Boolean = when (section) {
        Section.SETUP -> !setupAllReady
        Section.APPEARANCE, Section.NAVIGATION, Section.MAPS_AND_SERVICES, Section.ABOUT_AND_UPDATES -> true
        Section.OFFLINE_AND_CAMERAS, Section.ANDROID_AUTO_AND_ADVANCED -> false
    }
}
