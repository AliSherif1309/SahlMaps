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

    private data class SetupRowViews(
        val subtitle: TextView,
        val statusPill: TextView
    )

    private data class SettingsSectionEntry(
        val key: SettingsAccordionPolicy.Section,
        val container: LinearLayout,
        val body: LinearLayout,
        val chevron: ImageView,
        val summaryView: TextView,
        var defaultExpanded: Boolean,
        val searchTokens: MutableList<String> = mutableListOf()
    )

    private lateinit var offlineListContainer: LinearLayout
    private lateinit var tvOfflineStatus: TextView
    private lateinit var offlineProgressBar: ProgressBar
    private lateinit var btnCancelOffline: MaterialButton
    private lateinit var btnDownloadOffline: MaterialButton
    private lateinit var tvCameraTotal: TextView
    private lateinit var tvCameraStatus: TextView
    private var tvSetupSummary: TextView? = null
    private var tvHeroSetupPill: TextView? = null
    private var tvHeroThemePill: TextView? = null
    private var tvHeroCloudPill: TextView? = null
    private var tvTopBarReadyBadge: TextView? = null
    private val sectionEntries = linkedMapOf<SettingsAccordionPolicy.Section, SettingsSectionEntry>()
    private var setupGpsRow: SetupRowViews? = null
    private var setupLocPermRow: SetupRowViews? = null
    private var setupNotifRow: SetupRowViews? = null
    private var setupBatteryRow: SetupRowViews? = null
    private var setupTtsRow: SetupRowViews? = null
    private var lastSetupSnapshot: DeviceSetupEvaluator.Snapshot? = null
    private var fineLocationRequestedOnce = false
    private var notificationRequestedOnce = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ttsRecheckRunnable = Runnable {
        if (!isFinishing && !isDestroyed) refreshDeviceSetupCard()
    }
    private lateinit var uiPalette: SahlUiPalette
    private var activeDownloadHandle: OfflineRegionManager.DownloadHandle? = null
    private var loadedOfflineRegionNames: List<String> = emptyList()
    private var takeoutImportJob: kotlinx.coroutines.Job? = null
    private lateinit var cloudSync: CloudSyncManager
    private lateinit var accountSyncCardContainer: LinearLayout
    private var signingIn = false
    private val cloudStateListener: () -> Unit = {
        if (!isFinishing && !isDestroyed) renderAccountSyncCard()
    }

    private val fineLocationPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshDeviceSetupCard()
        }

    private val notificationPermLauncher =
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
                            getString(
                                R.string.settings_cameras_import_report_fmt,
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

    private val importTakeoutLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            startGoogleTakeoutImport(uri)
        }

    private fun resolveDocumentDisplayName(uri: android.net.Uri): String? = runCatching {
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
                                getString(R.string.settings_cameras_refreshed_fmt, count),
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

    private fun refreshCameraStatus(app: SahlMapsApp) {
        if (!::tvCameraStatus.isInitialized || !::tvCameraTotal.isInitialized) return
        val stats = app.cameraStore.getStats()
        val nf = java.text.NumberFormat.getIntegerInstance(Formatters.appLocale(this))
        sectionEntries[SettingsAccordionPolicy.Section.OFFLINE_AND_CAMERAS]?.summaryView?.text =
            getString(R.string.settings_offline_summary_fmt, nf.format(stats.totalActive))
        val importedTotal = stats.importedCount + stats.personalCount
        val lastMs = app.cameraStore.lastOsmRefreshMs()
        val updatedLabel = if (lastMs > 0L) {
            SimpleDateFormat("dd MMM yyyy", Formatters.appLocale(this)).format(Date(lastMs))
        } else {
            getString(R.string.settings_cameras_never)
        }
        val layerState = getString(
            if (app.prefs.showSpeedCameras) R.string.settings_cameras_layer_on
            else R.string.settings_cameras_layer_off
        )
        tvCameraTotal.text = getString(
            R.string.settings_cameras_summary_total_fmt,
            nf.format(stats.totalActive)
        )
        tvCameraStatus.text = buildString {
            append(
                getString(
                    R.string.settings_cameras_summary_breakdown_fmt,
                    nf.format(stats.builtInCount),
                    nf.format(importedTotal)
                )
            )
            append("\n")
            append(getString(R.string.settings_cameras_summary_meta_fmt, layerState, updatedLabel))
        }
    }

    private fun showManageCamerasDialog(app: SahlMapsApp, pal: SahlUiPalette) {
        val list = app.cameraStore.getCustomCameras()
        if (list.isEmpty()) {
            Toast.makeText(this, R.string.settings_cameras_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { cam: CameraPin ->
            val typeName = when (cam.type) {
                CameraType.SPEED -> getString(R.string.camera_speed)
                CameraType.SEATBELT_PHONE -> getString(R.string.camera_seatbelt_phone)
                CameraType.RED_LIGHT -> getString(R.string.camera_red_light)
                CameraType.AVERAGE_SPEED -> getString(R.string.camera_average_speed)
                CameraType.SURVEILLANCE -> getString(R.string.camera_surveillance)
            }
            val coords = String.format(Locale.US, "%.4f, %.4f", cam.lat, cam.lon)
            if (cam.label.isNotBlank()) "$typeName · ${cam.label} ($coords)" else "$typeName ($coords)"
        }.toTypedArray()

        val dialog = ArabicDialogBuilder(this)
            .setTitle(R.string.settings_cameras_manage)
            .setItems(labels) { _, which ->
                val selected = list[which]
                val confirm = ArabicDialogBuilder(this)
                    .setTitle(R.string.settings_cameras_delete_title)
                    .setMessage(labels[which])
                    .setPositiveButton(R.string.offline_delete) { _, _ ->
                        app.cameraStore.deleteCustomCamera(selected.id)
                        refreshCameraStatus(app)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .create()
                confirm.setOnShowListener {
                    confirm.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
                    val accent = if (pal.isDark) pal.gold else pal.emerald
                    confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
                    confirm.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
                }
                confirm.show()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
            val accent = if (pal.isDark) pal.gold else pal.emerald
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
            dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
        }
        dialog.show()
    }

    private fun promptOfflineName(
        defaultName: String,
        pal: SahlUiPalette,
        onConfirm: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            setText(defaultName)
            setSelection(defaultName.length)
            hint = getString(R.string.offline_name_hint)
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            background = roundedDrawable(pal.innerBg, 12f, this@SettingsActivity, pal.stroke, 1f)
            setPadding(dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 12f))
            setSingleLine()
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@SettingsActivity, 20f), dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 20f), dp(this@SettingsActivity, 4f))
            addView(input)
        }
        val dialog = ArabicDialogBuilder(this)
            .setTitle(R.string.offline_name_dialog_title)
            .setView(container)
            .setPositiveButton(R.string.offline_download_action) { _, _ ->
                onConfirm(input.text.toString().trim().ifBlank { defaultName })
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(roundedDrawable(pal.cardSurface, 20f, this, pal.stroke, 1f))
            val accent = if (pal.isDark) pal.gold else pal.emerald
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(pal.textSecondary)
            dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
        }
        dialog.show()
    }

    private fun refreshOfflineList(textCol: Int, mutedCol: Int) {
        OfflineRegionManager.listRegions(this) { regions ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                offlineListContainer.removeAllViews()
                loadedOfflineRegionNames = regions.map { it.name }
                if (regions.isEmpty()) {
                    offlineListContainer.addView(TextView(this).apply {
                        text = getString(R.string.offline_empty)
                        setTextColor(mutedCol)
                        textSize = 12f
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    })
                    return@runOnUiThread
                }
                regions.forEachIndexed { idx, info ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(this@SettingsActivity, 8f), 0, dp(this@SettingsActivity, 8f))
                        setOnClickListener {
                            val b = info.bounds ?: return@setOnClickListener
                            startActivity(Intent(this@SettingsActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                putExtra(
                                    MainActivity.EXTRA_JUMP_BOUNDS,
                                    doubleArrayOf(b.latitudeNorth, b.latitudeSouth, b.longitudeEast, b.longitudeWest)
                                )
                            })
                            finish()
                        }
                        addView(LinearLayout(this@SettingsActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(TextView(this@SettingsActivity).apply {
                                text = info.name
                                setTextColor(textCol)
                                textSize = 13.5f
                                setTypeface(typeface, Typeface.BOLD)
                                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            })
                            val mb = OfflineRegionManager.bytesToMb(info.sizeBytes)
                            val subText = if (!info.isComplete) {
                                "${getString(R.string.offline_size_mb_fmt, mb)} · ${getString(R.string.offline_region_incomplete)}"
                            } else {
                                getString(R.string.offline_size_mb_fmt, mb)
                            }
                            addView(TextView(this@SettingsActivity).apply {
                                text = subText
                                setTextColor(
                                    if (!info.isComplete) {
                                        ContextCompat.getColor(this@SettingsActivity, R.color.sahl_traffic_amber)
                                    } else {
                                        mutedCol
                                    }
                                )
                                textSize = 11.5f
                                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                            })
                        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        addView(TextView(this@SettingsActivity).apply {
                            text = getString(R.string.offline_delete)
                            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.sahl_traffic_red))
                            textSize = 13f
                            setTypeface(typeface, Typeface.BOLD)
                            setPadding(dp(this@SettingsActivity, 10f), dp(this@SettingsActivity, 4f), 0, dp(this@SettingsActivity, 4f))
                            setOnClickListener {
                                val dialog = ArabicDialogBuilder(this@SettingsActivity)
                                    .setTitle(R.string.offline_delete_title)
                                    .setMessage(getString(R.string.offline_delete_confirm_fmt, info.name))
                                    .setPositiveButton(R.string.offline_delete) { _, _ ->
                                        OfflineRegionManager.deleteRegion(
                                            region = info.region,
                                            onError = { err ->
                                                runOnUiThread {
                                                    if (!isFinishing && !isDestroyed) {
                                                        Toast.makeText(
                                                            this@SettingsActivity,
                                                            getString(R.string.offline_delete_failed_fmt, err),
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    }
                                                }
                                            }
                                        ) {
                                            refreshOfflineList(textCol, mutedCol)
                                        }
                                    }
                                    .setNegativeButton(R.string.cancel, null)
                                    .create()
                                dialog.setOnShowListener {
                                    dialog.window?.setBackgroundDrawable(
                                        roundedDrawable(uiPalette.cardSurface, 20f, this@SettingsActivity, uiPalette.stroke, 1f)
                                    )
                                    val accent = if (uiPalette.isDark) uiPalette.gold else uiPalette.emerald
                                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                                        ?.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.sahl_traffic_red))
                                    dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
                                        ?.setTextColor(uiPalette.textSecondary)
                                    dialog.findViewById<TextView>(android.R.id.title)?.setTextColor(accent)
                                    dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(uiPalette.textPrimary)
                                }
                                dialog.show()
                            }
                        })
                    }
                    offlineListContainer.addView(row)
                    if (idx < regions.lastIndex) {
                        offlineListContainer.addView(buildHairlineDivider(this, uiPalette))
                    }
                }
            }
        }
    }

    private fun applySetupStatusPill(pill: TextView, state: DeviceSetupEvaluator.ItemState) {
        val isReady = state == DeviceSetupEvaluator.ItemState.READY
        val readyAccent = if (uiPalette.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt()
        val readyFill = if (uiPalette.isDark) 0x241FD199 else 0x1F05664D
        val readyStroke = if (uiPalette.isDark) 0x801FD199.toInt() else 0x6605664D
        val enableBg = 0xFFE5BC54.toInt()
        val enableText = 0xFF091E18.toInt()
        if (isReady) {
            pill.text = getString(R.string.settings_setup_status_ready)
            pill.setTextColor(readyAccent)
            pill.background = roundedDrawable(
                fillColor = readyFill,
                radiusDp = 999f,
                context = this,
                strokeColor = readyStroke,
                strokeDp = 1f
            )
        } else {
            pill.text = getString(R.string.settings_setup_status_enable)
            pill.setTextColor(enableText)
            pill.background = roundedDrawable(
                fillColor = enableBg,
                radiusDp = 999f,
                context = this,
                strokeColor = 0x40091E18,
                strokeDp = 0.8f
            )
        }
    }

    private fun refreshDeviceSetupCard() {
        val app = application as? SahlMapsApp ?: return
        val snap = DeviceSetupEvaluator.inspectSystem(
            context = this,
            ttsReady = app.navEngine.isVoiceGuidanceReady()
        )
        lastSetupSnapshot = snap

        tvSetupSummary?.let { summary ->
            val summaryText = getString(R.string.settings_setup_summary_ready_fmt, snap.readyCount, snap.totalCount)
            summary.text = summaryText
            val readyColor = if (uiPalette.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt()
            val warnColor = if (uiPalette.isDark) 0xFFE5BC54.toInt() else 0xFFB45309.toInt()
            val color = if (snap.allReady) readyColor else warnColor
            val bg = if (snap.allReady) {
                if (uiPalette.isDark) 0x241FD199 else 0x1F05664D
            } else {
                if (uiPalette.isDark) 0x24E5BC54 else 0x1FB45309
            }
            summary.setTextColor(color)
            summary.background = roundedDrawable(bg, 999f, this, color, 0.8f)

            tvHeroSetupPill?.let { pill ->
                pill.text = summaryText
                pill.setTextColor(color)
                pill.background = roundedDrawable(bg, 999f, this, color, 0.9f)
            }
            tvTopBarReadyBadge?.let { badge ->
                badge.text = summaryText
                badge.setTextColor(color)
                badge.background = roundedDrawable(bg, 999f, this, color, 0.9f)
                badge.visibility = View.VISIBLE
            }
            sectionEntries[SettingsAccordionPolicy.Section.SETUP]?.summaryView?.text = summaryText
        }

        setupGpsRow?.let { row ->
            row.subtitle.text = getString(
                if (snap.gpsServicesEnabled) R.string.setup_gps_sub_ready else R.string.setup_gps_sub_needed
            )
            applySetupStatusPill(row.statusPill, snap.gpsState)
        }

        setupLocPermRow?.let { row ->
            row.subtitle.text = getString(
                when {
                    snap.locationPermissionState == DeviceSetupEvaluator.ItemState.READY -> R.string.setup_loc_perm_sub_ready
                    snap.needsBackgroundLocationOnly -> R.string.setup_loc_perm_sub_bg_needed
                    else -> R.string.setup_loc_perm_sub_needed
                }
            )
            applySetupStatusPill(row.statusPill, snap.locationPermissionState)
        }

        setupNotifRow?.let { row ->
            row.subtitle.text = getString(
                if (snap.notificationsState == DeviceSetupEvaluator.ItemState.READY) {
                    R.string.setup_notif_sub_ready
                } else {
                    R.string.setup_notif_sub_needed
                }
            )
            applySetupStatusPill(row.statusPill, snap.notificationsState)
        }

        setupBatteryRow?.let { row ->
            row.subtitle.text = getString(
                if (snap.batteryOptimizationIgnored) R.string.setup_battery_sub_ready else R.string.setup_battery_sub_needed
            )
            applySetupStatusPill(row.statusPill, snap.batteryOptimizationState)
        }

        setupTtsRow?.let { row ->
            row.subtitle.text = getString(
                if (snap.ttsReady) R.string.setup_tts_sub_ready else R.string.setup_tts_sub_needed
            )
            applySetupStatusPill(row.statusPill, snap.ttsState)
        }

        if (snap.locationPermissionState == DeviceSetupEvaluator.ItemState.READY) {
            com.sahl.maps.nav.NavigationService.clearBackgroundLocationBlockedIfGranted(this)
            com.sahl.maps.nav.NavigationService.resumeIfCarSessionPending(this)
        }
    }

    private fun openAppDetailsSettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null)
                )
            )
        }
    }

    private fun handleLocationPermissionTap() {
        val snap = lastSetupSnapshot ?: return
        if (!snap.fineLocationGranted) {
            val canRequest = !fineLocationRequestedOnce ||
                shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
            if (canRequest) {
                fineLocationRequestedOnce = true
                fineLocationPermLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            } else {
                openAppDetailsSettings()
            }
        } else {
            openAppDetailsSettings()
        }
    }

    private fun handleNotificationsTap() {
        val snap = lastSetupSnapshot ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !snap.postNotificationsGranted) {
            val canRequest = !notificationRequestedOnce ||
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            if (canRequest) {
                notificationRequestedOnce = true
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        val opened = runCatching {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                }
            )
        }.isSuccess
        if (!opened) openAppDetailsSettings()
    }

    private fun openBatteryOptimizationSettings() {
        val opened = runCatching {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.isSuccess
        if (!opened) openAppDetailsSettings()
    }

    private fun openAndroidTtsSettings() {
        val openedTts = runCatching {
            startActivity(Intent("com.android.settings.TTS_SETTINGS"))
        }.isSuccess
        if (openedTts) return
        val openedInstall = runCatching {
            startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
        }.isSuccess
        if (openedInstall) return
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun handleVoiceTtsTap(app: SahlMapsApp) {
        if (app.navEngine.isVoiceGuidanceReady()) {
            app.navEngine.speakTestPrompt(getString(R.string.setup_tts_test_spoken))
            Toast.makeText(this, R.string.setup_tts_testing_toast, Toast.LENGTH_SHORT).show()
        } else {
            openAndroidTtsSettings()
        }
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

    private fun renderAccountSyncCard() {
        if (!::accountSyncCardContainer.isInitialized) return
        val pal = uiPalette
        val sahlBgDark = 0xFF091E18.toInt()
        val sahlSurfaceDark = 0xFF0E2A22.toInt()
        val sahlGold = 0xFFE5BC54.toInt()
        val cardBg = if (pal.isDark) sahlSurfaceDark else pal.cardSurface
        val cardBorder = if (pal.isDark) 0x66E5BC54 else pal.hairline
        val panelBg = if (pal.isDark) sahlBgDark else pal.innerBg
        val panelBorder = if (pal.isDark) 0xFF1F3F36.toInt() else pal.hairline
        val accent = if (pal.isDark) sahlGold else pal.emerald
        val primaryBtnText = if (pal.isDark) sahlBgDark else 0xFFF4F7F5.toInt()
        val dangerColor = ContextCompat.getColor(this, R.color.sahl_traffic_red)

        accountSyncCardContainer.removeAllViews()

        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(this@SettingsActivity, 10f))
        }
        val iconBadge = ImageView(this).apply {
            setImageResource(R.drawable.ic_cloud)
            imageTintList = ColorStateList.valueOf(accent)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedDrawable(
                fillColor = if (pal.isDark) 0x22E5BC54 else 0x140E2A22,
                radiusDp = 16f,
                context = this@SettingsActivity,
                strokeColor = panelBorder,
                strokeDp = 0.8f
            )
            val p = dp(this@SettingsActivity, 7f)
            setPadding(p, p, p, p)
        }
        headerRow.addView(iconBadge, LinearLayout.LayoutParams(dp(this, 34f), dp(this, 34f)).apply {
            marginEnd = dp(this@SettingsActivity, 10f)
        })
        headerRow.addView(TextView(this).apply {
            text = getString(R.string.cloud_sync_card_title)
            setTextColor(accent)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        inner.addView(headerRow)

        val account = cloudSync.currentAccount
        tvHeroCloudPill?.let { pill ->
            if (account == null) {
                pill.text = getString(R.string.cloud_sync_card_title)
                pill.setTextColor(pal.textSecondary)
                pill.background = roundedDrawable(
                    if (pal.isDark) 0x1EFFFFFF else 0x100B5D4B,
                    999f,
                    this,
                    pal.hairline,
                    0.9f
                )
            } else {
                val synced = cloudSync.isOnline() && cloudSync.syncState != CloudSyncManager.SyncState.ERROR
                val fg = if (synced) {
                    if (pal.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt()
                } else pal.textSecondary
                val bg = if (synced) {
                    if (pal.isDark) 0x241FD199 else 0x1F05664D
                } else {
                    if (pal.isDark) 0x1EFFFFFF else 0x100B5D4B
                }
                pill.text = getString(
                    if (synced) R.string.cloud_sync_status_synced else R.string.cloud_sync_status_offline
                )
                pill.setTextColor(fg)
                pill.background = roundedDrawable(bg, 999f, this, fg, 0.85f)
            }
        }
        if (account == null) {
            inner.addView(TextView(this).apply {
                text = getString(R.string.cloud_sync_desc)
                setTextColor(pal.textSecondary)
                textSize = 12.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, 0, 0, dp(this@SettingsActivity, 12f))
            })

            val signInBtn = MaterialButton(this).apply {
                text = getString(if (signingIn) R.string.cloud_sync_signing_in else R.string.cloud_sync_sign_in)
                setTextColor(primaryBtnText)
                backgroundTintList = ColorStateList.valueOf(accent)
                cornerRadius = dp(this@SettingsActivity, 14f)
                isAllCaps = false
                isEnabled = !signingIn
                alpha = if (signingIn) 0.72f else 1f
                setTypeface(typeface, Typeface.BOLD)
                attachSahlPressSpring()
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    startGoogleSignIn()
                }
            }
            inner.addView(signInBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        } else {
            val identityPanel = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedDrawable(panelBg, 14f, this@SettingsActivity, panelBorder, 1f)
                setPadding(dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 10f), dp(this@SettingsActivity, 12f), dp(this@SettingsActivity, 10f))
            }

            val initial = (account.displayName.firstOrNull() ?: account.email.firstOrNull() ?: 'S')
                .uppercaseChar().toString()
            val avatarBadge = TextView(this).apply {
                text = initial
                textSize = 15.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(primaryBtnText)
                background = roundedDrawable(accent, 20f, this@SettingsActivity)
            }
            identityPanel.addView(avatarBadge, LinearLayout.LayoutParams(dp(this, 38f), dp(this, 38f)).apply {
                marginEnd = dp(this@SettingsActivity, 10f)
            })

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@SettingsActivity).apply {
                    text = account.displayName.ifBlank { account.email }
                    setTextColor(pal.textPrimary)
                    textSize = 14f
                    setTypeface(typeface, Typeface.BOLD)
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                if (account.email.isNotBlank() && account.email != account.displayName) {
                    addView(TextView(this@SettingsActivity).apply {
                        text = account.email
                        setTextColor(pal.textSecondary)
                        textSize = 12f
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        setPadding(0, dp(this@SettingsActivity, 2f), 0, 0)
                    })
                }
            }
            identityPanel.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(this@SettingsActivity, 8f)
            })

            val effectiveState = if (!cloudSync.isOnline()) CloudSyncManager.SyncState.OFFLINE else cloudSync.syncState
            val (statusLabel, statusFg, statusBg, statusStroke) = when (effectiveState) {
                CloudSyncManager.SyncState.SYNCING -> listOf(
                    getString(R.string.cloud_sync_status_syncing),
                    accent,
                    if (pal.isDark) 0x24E5BC54 else 0x1F0E2A22,
                    if (pal.isDark) 0x80E5BC54.toInt() else 0x550E2A22
                )
                CloudSyncManager.SyncState.OFFLINE -> listOf(
                    getString(R.string.cloud_sync_status_offline),
                    pal.textSecondary,
                    if (pal.isDark) 0xFF162C25.toInt() else 0x18586E66,
                    panelBorder
                )
                CloudSyncManager.SyncState.ERROR -> listOf(
                    getString(R.string.cloud_sync_status_error),
                    dangerColor,
                    if (pal.isDark) 0x28EF4444 else 0x1AEF4444,
                    0x66EF4444
                )
                else -> listOf(
                    getString(R.string.cloud_sync_status_synced),
                    if (pal.isDark) 0xFF1FD199.toInt() else 0xFF05664D.toInt(),
                    if (pal.isDark) 0x241FD199 else 0x1F05664D,
                    if (pal.isDark) 0x801FD199.toInt() else 0x6605664D
                )
            }
            val statusPill = TextView(this).apply {
                text = statusLabel as String
                setTextColor(statusFg as Int)
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                background = roundedDrawable(
                    fillColor = statusBg as Int,
                    radiusDp = 999f,
                    context = this@SettingsActivity,
                    strokeColor = statusStroke as Int,
                    strokeDp = 0.9f
                )
                setPadding(dp(this@SettingsActivity, 10f), dp(this@SettingsActivity, 4f), dp(this@SettingsActivity, 10f), dp(this@SettingsActivity, 4f))
            }
            identityPanel.addView(statusPill)
            inner.addView(identityPanel, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(this@SettingsActivity, 8f) })

            if (cloudSync.lastSyncAt > 0L) {
                val formatted = DateFormat.getMediumDateFormat(this).format(Date(cloudSync.lastSyncAt)) +
                    " " + DateFormat.getTimeFormat(this).format(Date(cloudSync.lastSyncAt))
                inner.addView(TextView(this).apply {
                    text = getString(R.string.cloud_sync_last_fmt, formatted)
                    setTextColor(pal.textSecondary)
                    textSize = 11.5f
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(dp(this@SettingsActivity, 2f), 0, dp(this@SettingsActivity, 2f), dp(this@SettingsActivity, 10f))
                })
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val syncNowBtn = MaterialButton(this).apply {
                text = getString(R.string.cloud_sync_sync_now)
                setIconResource(R.drawable.ic_sync)
                iconTint = ColorStateList.valueOf(primaryBtnText)
                iconSize = dp(this@SettingsActivity, 18f)
                setTextColor(primaryBtnText)
                backgroundTintList = ColorStateList.valueOf(accent)
                cornerRadius = dp(this@SettingsActivity, 14f)
                isAllCaps = false
                setTypeface(typeface, Typeface.BOLD)
                attachSahlPressSpring()
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    cloudSync.syncNow { changed, ok ->
                        if (isFinishing || isDestroyed) return@syncNow
                        renderAccountSyncCard()
                        (application as? SahlMapsApp)?.let { appRef -> refreshCameraStatus(appRef) }
                        val msg = when {
                            !ok && !cloudSync.isOnline() -> getString(R.string.cloud_sync_status_offline)
                            !ok -> getString(R.string.cloud_sync_failed)
                            changed -> getString(R.string.cloud_sync_done_updated)
                            else -> getString(R.string.cloud_sync_done_ok)
                        }
                        Toast.makeText(this@SettingsActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val signOutBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.cloud_sync_sign_out)
                setTextColor(dangerColor)
                strokeColor = ColorStateList.valueOf(dangerColor)
                strokeWidth = dp(this@SettingsActivity, 1f)
                cornerRadius = dp(this@SettingsActivity, 14f)
                isAllCaps = false
                setTypeface(typeface, Typeface.BOLD)
                attachSahlPressSpring()
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    showSignOutConfirmSheet()
                }
            }
            btnRow.addView(syncNowBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(this@SettingsActivity, 8f)
            })
            btnRow.addView(signOutBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            inner.addView(btnRow)
        }

        // Hairline divider + Saved Places Google Maps Takeout Import row
        inner.addView(View(this).apply {
            setBackgroundColor(panelBorder)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(this, 1f).coerceAtLeast(1)
        ).apply {
            topMargin = dp(this@SettingsActivity, 14f)
            bottomMargin = dp(this@SettingsActivity, 12f)
        })

        val importRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(panelBg, 14f, this@SettingsActivity, panelBorder, 1f)
            setPadding(
                dp(this@SettingsActivity, 12f),
                dp(this@SettingsActivity, 11f),
                dp(this@SettingsActivity, 12f),
                dp(this@SettingsActivity, 11f)
            )
            attachSahlPressSpring()
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                importTakeoutLauncher.launch(
                    arrayOf(
                        "application/zip",
                        "application/x-zip-compressed",
                        "application/json",
                        "text/csv",
                        "text/comma-separated-values",
                        "text/plain",
                        "application/octet-stream",
                        "*/*"
                    )
                )
            }
        }
        val importIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_download)
            imageTintList = ColorStateList.valueOf(accent)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = roundedDrawable(
                fillColor = if (pal.isDark) 0x22E5BC54 else 0x140E2A22,
                radiusDp = 16f,
                context = this@SettingsActivity,
                strokeColor = panelBorder,
                strokeDp = 0.8f
            )
            val p = dp(this@SettingsActivity, 7f)
            setPadding(p, p, p, p)
        }
        importRow.addView(importIcon, LinearLayout.LayoutParams(dp(this, 34f), dp(this, 34f)).apply {
            marginEnd = dp(this@SettingsActivity, 10f)
        })
        val importTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.takeout_import_title)
                setTextColor(pal.textPrimary)
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.takeout_import_sub)
                setTextColor(pal.textSecondary)
                textSize = 11.5f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                setPadding(0, dp(this@SettingsActivity, 2f), 0, 0)
            })
        }
        importRow.addView(importTextCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        inner.addView(importRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val syncCard = MaterialCardView(this).apply {
            setCardBackgroundColor(cardBg)
            radius = dp(this@SettingsActivity, 16f).toFloat()
            strokeColor = cardBorder
            strokeWidth = dp(this@SettingsActivity, 1f)
            cardElevation = dp(this@SettingsActivity, 2f).toFloat()
            addView(inner)
        }
        accountSyncCardContainer.addView(syncCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        ArabicFonts.watchRoot(accountSyncCardContainer)
    }

    private fun startGoogleSignIn() {
        if (signingIn) return
        signingIn = true
        renderAccountSyncCard()
        cloudSync.signInWithGoogle(this) { ok, errorMessage ->
            signingIn = false
            if (isFinishing || isDestroyed) return@signInWithGoogle
            renderAccountSyncCard()
            if (ok) {
                Toast.makeText(this, R.string.cloud_sync_signed_in_msg, Toast.LENGTH_SHORT).show()
            } else if (!errorMessage.isNullOrBlank()) {
                showCloudSyncMessageSheet(getString(R.string.cloud_sync_card_title), errorMessage)
            }
        }
    }

    private fun showSignOutConfirmSheet() {
        val pal = uiPalette
        val dangerColor = ContextCompat.getColor(this, R.color.sahl_traffic_red)
        val sheet = BottomSheetDialog(this)
        val root = createSheetRoot(this, pal)
        root.addView(TextView(this).apply {
            text = getString(R.string.cloud_sync_sign_out_title)
            setTextColor(if (pal.isDark) pal.gold else pal.emerald)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.cloud_sync_sign_out_msg)
            setTextColor(pal.textPrimary)
            textSize = 14f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@SettingsActivity, 18f))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cancelBtn = sahlOutlinedButton(getString(R.string.cancel), pal) { sheet.dismiss() }
        val confirmBtn = MaterialButton(this).apply {
            text = getString(R.string.cloud_sync_sign_out)
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = ColorStateList.valueOf(dangerColor)
            cornerRadius = dp(this@SettingsActivity, 14f)
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            attachSahlPressSpring()
            setOnClickListener {
                sheet.dismiss()
                cloudSync.signOut { renderAccountSyncCard() }
            }
        }
        row.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(this@SettingsActivity, 10f)
        })
        row.addView(confirmBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row)
        sheet.setContentView(root)
        sheet.window?.let { ArabicFonts.watch(it) }
        sheet.show()
    }

    private fun showCloudSyncMessageSheet(title: String, message: String) {
        val pal = uiPalette
        val accent = if (pal.isDark) pal.gold else pal.emerald
        val btnText = if (pal.isDark) 0xFF091E18.toInt() else 0xFFF4F7F5.toInt()
        val sheet = BottomSheetDialog(this)
        val root = createSheetRoot(this, pal)
        root.addView(TextView(this).apply {
            text = title
            setTextColor(accent)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
        })
        root.addView(TextView(this).apply {
            text = message
            setTextColor(pal.textPrimary)
            textSize = 14f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@SettingsActivity, 18f))
        })
        val okBtn = MaterialButton(this).apply {
            text = getString(R.string.cloud_sync_ok)
            setTextColor(btnText)
            backgroundTintList = ColorStateList.valueOf(accent)
            cornerRadius = dp(this@SettingsActivity, 14f)
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            attachSahlPressSpring()
            setOnClickListener { sheet.dismiss() }
        }
        root.addView(okBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        sheet.setContentView(root)
        sheet.window?.let { ArabicFonts.watch(it) }
        sheet.show()
    }

    private fun startGoogleTakeoutImport(uri: android.net.Uri) {
        val app = application as SahlMapsApp
        val pal = uiPalette
        val accent = if (pal.isDark) 0xFFE5BC54.toInt() else pal.emerald
        val btnText = if (pal.isDark) 0xFF091E18.toInt() else 0xFFF4F7F5.toInt()
        val fileName = resolveDocumentDisplayName(uri)

        takeoutImportJob?.cancel()

        val sheet = BottomSheetDialog(this)
        sheet.setCancelable(false)
        val root = createSheetRoot(this, pal)

        val titleView = TextView(this).apply {
            text = getString(R.string.takeout_import_title)
            setTextColor(accent)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, 0, 0, dp(this@SettingsActivity, 10f))
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(accent)
            indeterminateTintList = ColorStateList.valueOf(accent)
        }
        val statusText = TextView(this).apply {
            text = getString(R.string.takeout_import_reading)
            setTextColor(pal.textPrimary)
            textSize = 14f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(0, dp(this@SettingsActivity, 10f), 0, dp(this@SettingsActivity, 6f))
        }
        val detailText = TextView(this).apply {
            setTextColor(pal.textSecondary)
            textSize = 12.5f
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            visibility = View.GONE
            setPadding(0, 0, 0, dp(this@SettingsActivity, 14f))
        }
        val actionBtn = MaterialButton(this).apply {
            text = getString(R.string.cancel)
            setTextColor(pal.textPrimary)
            backgroundTintList = ColorStateList.valueOf(if (pal.isDark) 0xFF0E2A22.toInt() else pal.innerBg)
            strokeColor = ColorStateList.valueOf(pal.hairline)
            strokeWidth = dp(this@SettingsActivity, 1f)
            cornerRadius = dp(this@SettingsActivity, 14f)
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            attachSahlPressSpring()
            setOnClickListener {
                takeoutImportJob?.cancel()
                sheet.dismiss()
            }
        }

        root.addView(titleView)
        root.addView(progressBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(statusText)
        root.addView(detailText)
        root.addView(actionBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(this@SettingsActivity, 10f)
        })

        sheet.setContentView(root)
        sheet.window?.let { ArabicFonts.watch(it) }
        sheet.show()

        fun showFinalSheetState(summary: String, detail: String? = null) {
            progressBar.visibility = View.GONE
            statusText.text = summary
            if (!detail.isNullOrBlank()) {
                detailText.text = detail
                detailText.visibility = View.VISIBLE
            }
            sheet.setCancelable(true)
            actionBtn.text = getString(R.string.cloud_sync_ok)
            actionBtn.setTextColor(btnText)
            actionBtn.backgroundTintList = ColorStateList.valueOf(accent)
            actionBtn.strokeWidth = 0
            actionBtn.setOnClickListener { sheet.dismiss() }
        }

        val biasPoint = app.navEngine.state.value.displayLocation
        takeoutImportJob = lifecycleScope.launch {
            val result = runCatching {
                val bytes = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read selected file.")
                }
                GoogleTakeoutImporter.importFromBytesWithAndroidResolvers(
                    context = this@SettingsActivity,
                    bytes = bytes,
                    fileName = fileName,
                    savedPlacesStore = app.savedPlaces,
                    prefs = app.prefs,
                    biasPoint = biasPoint,
                    onProgress = { current, total ->
                        mainHandler.post {
                            if (!isFinishing && !isDestroyed && sheet.isShowing) {
                                progressBar.isIndeterminate = false
                                progressBar.max = total.coerceAtLeast(1)
                                progressBar.progress = current.coerceIn(0, total)
                                statusText.text = getString(R.string.takeout_import_resolving_fmt, current, total)
                            }
                        }
                    }
                )
            }
            if (isFinishing || isDestroyed) return@launch
            result.onSuccess { report ->
                if (report.importedCount > 0) {
                    cloudSync.onLocalWrite()
                    if (cloudSync.isSignedIn && cloudSync.isOnline()) {
                        cloudSync.syncNow()
                    }
                }
                val summary = when {
                    report.importedCount == 0 && report.skippedDuplicates == 0 && report.unresolvedCount == 0 ->
                        getString(R.string.takeout_import_nothing_found)
                    report.unresolvedCount > 0 ->
                        getString(
                            R.string.takeout_import_summary_unresolved_fmt,
                            report.importedCount,
                            report.skippedDuplicates,
                            report.unresolvedCount
                        )
                    else ->
                        getString(
                            R.string.takeout_import_summary_fmt,
                            report.importedCount,
                            report.skippedDuplicates
                        )
                }
                val detail = report.categoriesImported
                    .takeIf { it.isNotEmpty() }
                    ?.sortedWith(String.CASE_INSENSITIVE_ORDER)
                    ?.joinToString(" · ")
                    ?.let { getString(R.string.takeout_import_categories_fmt, it) }
                showFinalSheetState(summary, detail)
                renderAccountSyncCard()
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) {
                    Toast.makeText(this@SettingsActivity, R.string.takeout_import_cancelled, Toast.LENGTH_SHORT).show()
                } else {
                    val reason = err.localizedMessage?.take(140).orEmpty().ifBlank { "Read error" }
                    showFinalSheetState(getString(R.string.takeout_import_failed_fmt, reason))
                }
            }
        }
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
