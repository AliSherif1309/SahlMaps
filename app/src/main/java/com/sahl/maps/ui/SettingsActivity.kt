package com.sahl.maps.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.aly.typography.ArabicDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.sahl.maps.BuildConfig
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CrashLogStore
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

class SettingsActivity : AppCompatActivity() {

    private lateinit var offlineListContainer: LinearLayout
    private lateinit var tvOfflineStatus: TextView
    private lateinit var offlineProgressBar: ProgressBar
    private lateinit var btnCancelOffline: MaterialButton
    private lateinit var btnDownloadOffline: MaterialButton
    private lateinit var uiPalette: SahlUiPalette
    private var activeDownloadHandle: OfflineRegionManager.DownloadHandle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SahlMapsApp
        val prefs = app.prefs

        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val systemDark = uiMode == Configuration.UI_MODE_NIGHT_YES
        val isDark = SahlMapStyles.resolveTheme(prefs.mapTheme, systemDark) == SahlMapStyles.MapTheme.DOHA_DUSK
        val pal = SahlUiPalette.of(this, isDark)
        uiPalette = pal
        val accentTitle = if (pal.isDark) pal.gold else pal.emerald
        val textDark = ContextCompat.getColor(this, R.color.sahl_text_dark)

        // Sticky top app bar (back arrow + "Settings") – insets applied below.
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(pal.cardSurface)
            elevation = dp(this@SettingsActivity, 4f).toFloat()
        }
        val backBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            imageTintList = ColorStateList.valueOf(accentTitle)
            background = null
            contentDescription = getString(R.string.settings_back)
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(this, 48f), dp(this, 56f)))
        topBar.addView(TextView(this).apply {
            text = getString(R.string.settings_header)
            setTextColor(accentTitle)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(pal.innerBg)
            isFillViewport = true
            clipToPadding = false
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 24f))
        }
        scroll.addView(col)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.innerBg)
            addView(topBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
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

        fun card(title: String?, strokeColor: Int = pal.hairline, build: LinearLayout.() -> Unit): MaterialCardView {
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f), dp(this@SettingsActivity, 16f), dp(this@SettingsActivity, 14f))
                if (title != null) addView(TextView(this@SettingsActivity).apply {
                    text = title
                    setTextColor(accentTitle)
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    setPadding(0, 0, 0, dp(this@SettingsActivity, 10f))
                })
                build()
            }
            return MaterialCardView(this).apply {
                setCardBackgroundColor(pal.cardSurface)
                radius = dp(this@SettingsActivity, 16f).toFloat()
                this.strokeColor = strokeColor
                strokeWidth = dp(this@SettingsActivity, 1f)
                cardElevation = dp(this@SettingsActivity, 2f).toFloat()
                addView(inner)
            }
        }
        fun addCard(c: View) = col.addView(c, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(this@SettingsActivity, 12f) })
        fun toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = MaterialSwitch(this).apply {
            text = label
            setTextColor(pal.textPrimary)
            isChecked = checked
            minHeight = dp(this@SettingsActivity, 48f)
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }

        // Sleek Brand Header Card
        addCard(card(null) {
            val headerRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iconFrame = ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_launcher_foreground)
                background = roundedDrawable(pal.emerald, 14f, this@SettingsActivity, pal.gold, 1.2f)
                val p = dp(this@SettingsActivity, 4f)
                setPadding(p, p, p, p)
            }
            headerRow.addView(iconFrame, LinearLayout.LayoutParams(dp(this@SettingsActivity, 48f), dp(this@SettingsActivity, 48f)).apply {
                marginEnd = dp(this@SettingsActivity, 14f)
            })
            val titleCol = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.app_name)
                    setTextColor(pal.textPrimary)
                    textSize = 18f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.settings_version_fmt, BuildConfig.VERSION_NAME)
                    setTextColor(accentTitle)
                    textSize = 12f
                    setTypeface(typeface, Typeface.BOLD)
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                })
            }
            headerRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(headerRow)
        })

        // Visual Map Theme Swatch Cards
        addCard(card(getString(R.string.settings_theme_label)) {
            val themes = listOf(
                Triple(SahlMapStyles.MapTheme.AUTO, getString(R.string.theme_auto), intArrayOf(0xFF0E4D3B.toInt(), 0xFFF3F0E6.toInt())),
                Triple(SahlMapStyles.MapTheme.DOHA_DUSK, getString(R.string.theme_doha_dusk), intArrayOf(0xFF131C19.toInt(), 0xFF0E4D3B.toInt())),
                Triple(SahlMapStyles.MapTheme.DAYLIGHT_CREAM, getString(R.string.theme_daylight_cream), intArrayOf(0xFFF3F0E6.toInt(), 0xFFDFD9C8.toInt()))
            )
            val swatchRow = LinearLayout(this@SettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
            val cards = mutableListOf<Triple<SahlMapStyles.MapTheme, MaterialCardView, TextView>>()

            fun refreshSwatches(active: SahlMapStyles.MapTheme) {
                cards.forEach { (theme, cardView, labelView) ->
                    val sel = theme == active
                    cardView.setCardBackgroundColor(if (sel) pal.emerald else pal.innerBg)
                    cardView.strokeColor = if (sel) pal.gold else pal.hairline
                    cardView.strokeWidth = dp(this@SettingsActivity, if (sel) 2f else 1f)
                    labelView.setTextColor(if (sel) textDark else pal.textPrimary)
                    labelView.setTypeface(labelView.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                }
            }

            themes.forEachIndexed { idx, (theme, label, colors) ->
                val labelView = TextView(this@SettingsActivity).apply {
                    text = label
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setPadding(0, dp(this@SettingsActivity, 6f), 0, 0)
                }
                val swatchCard = MaterialCardView(this@SettingsActivity).apply {
                    radius = dp(this@SettingsActivity, 14f).toFloat()
                    cardElevation = 0f
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        prefs.mapTheme = theme
                        refreshSwatches(theme)
                    }
                }
                swatchCard.addView(LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 10f), dp(this@SettingsActivity, 8f), dp(this@SettingsActivity, 10f))
                    val previewStrip = LinearLayout(this@SettingsActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        clipToOutline = true
                        background = roundedDrawable(colors[0], 8f, this@SettingsActivity, pal.gold, 1f)
                        addView(View(this@SettingsActivity).apply { setBackgroundColor(colors[0]) }, LinearLayout.LayoutParams(0, dp(this@SettingsActivity, 24f), 1f))
                        addView(View(this@SettingsActivity).apply { setBackgroundColor(colors[1]) }, LinearLayout.LayoutParams(0, dp(this@SettingsActivity, 24f), 1f))
                    }
                    addView(previewStrip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(this@SettingsActivity, 24f)))
                    addView(labelView)
                })
                cards.add(Triple(theme, swatchCard, labelView))
                swatchRow.addView(swatchCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < themes.lastIndex) marginEnd = dp(this@SettingsActivity, 8f)
                })
            }
            refreshSwatches(prefs.mapTheme)
            addView(swatchRow)
        })

        // Navigation Avatar & Color Picker Card
        addCard(card(getString(R.string.settings_nav_avatar_title)) {
            addView(
                NavAvatarPickerUi.buildNavAvatarPickerContent(
                    context = this@SettingsActivity,
                    pal = pal,
                    initialStyle = prefs.navAvatarStyle,
                    initialColor = prefs.navAvatarColor
                ) { style, color ->
                    prefs.navAvatarStyle = style
                    prefs.navAvatarColor = color
                }
            )
        })

        // Segmented Pill Selector for Map Road Labels Language
        addCard(card(getString(R.string.settings_label_lang)) {
            val langs = listOf(
                MapsPrefs.LabelLanguage.AUTO to getString(R.string.label_lang_auto),
                MapsPrefs.LabelLanguage.ARABIC to getString(R.string.label_lang_ar),
                MapsPrefs.LabelLanguage.ENGLISH to getString(R.string.label_lang_en)
            )
            val segRow = LinearLayout(this@SettingsActivity).apply { orientation = LinearLayout.HORIZONTAL }
            val pills = mutableListOf<Pair<MapsPrefs.LabelLanguage, MaterialCardView>>()
            val pillTexts = mutableListOf<Pair<MapsPrefs.LabelLanguage, TextView>>()

            fun refreshLangPills(active: MapsPrefs.LabelLanguage) {
                pills.forEach { (lang, c) ->
                    val sel = lang == active
                    c.setCardBackgroundColor(if (sel) pal.emerald else pal.innerBg)
                    c.strokeColor = if (sel) pal.gold else pal.hairline
                    c.strokeWidth = dp(this@SettingsActivity, if (sel) 1.5f else 1f)
                }
                pillTexts.forEach { (lang, tv) ->
                    val sel = lang == active
                    tv.setTextColor(if (sel) textDark else pal.textPrimary)
                    tv.setTypeface(tv.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                }
            }

            langs.forEachIndexed { idx, (lang, label) ->
                val tv = TextView(this@SettingsActivity).apply {
                    text = label
                    textSize = 12f
                    gravity = Gravity.CENTER
                    maxLines = 2
                    setPadding(dp(this@SettingsActivity, 6f), dp(this@SettingsActivity, 10f), dp(this@SettingsActivity, 6f), dp(this@SettingsActivity, 10f))
                }
                val pillCard = MaterialCardView(this@SettingsActivity).apply {
                    radius = dp(this@SettingsActivity, 12f).toFloat()
                    cardElevation = 0f
                    addView(tv)
                    setOnClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        prefs.labelLanguage = lang
                        refreshLangPills(lang)
                    }
                }
                pills.add(lang to pillCard)
                pillTexts.add(lang to tv)
                segRow.addView(pillCard, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < langs.lastIndex) marginEnd = dp(this@SettingsActivity, 8f)
                })
            }
            refreshLangPills(prefs.labelLanguage)
            addView(segRow)
        })

        // Navigation toggles with hairline dividers
        addCard(card(getString(R.string.settings_section_navigation)) {
            val navToggles = listOf(
                toggle(getString(R.string.settings_traffic_label), prefs.showTraffic) { prefs.showTraffic = it },
                toggle(getString(R.string.settings_voice_label), prefs.voiceEnabled) { prefs.voiceEnabled = it },
                toggle(getString(R.string.settings_prayer_eta_label), prefs.prayerEtaEnabled) { prefs.prayerEtaEnabled = it },
                toggle(getString(R.string.settings_speed_alerts), prefs.speedAlertsEnabled) { prefs.speedAlertsEnabled = it },
                toggle(getString(R.string.settings_avoid_tolls), prefs.avoidTolls) { prefs.avoidTolls = it },
                toggle(getString(R.string.settings_avoid_highways), prefs.avoidHighways) { prefs.avoidHighways = it },
                toggle(getString(R.string.settings_avoid_ferries), prefs.avoidFerries) { prefs.avoidFerries = it }
            )
            navToggles.forEachIndexed { idx, sw ->
                addView(sw)
                if (idx < navToggles.lastIndex) addView(buildHairlineDivider(this@SettingsActivity, pal))
            }
        })

        // Offline Maps Card
        val offlineCard = card(getString(R.string.offline_title)) {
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
                setBackgroundColor(pal.emerald)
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
                val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date())
                val defaultName = getString(R.string.offline_default_area_fmt, stamp)
                promptOfflineName(defaultName, pal) { regionName ->
                    activeDownloadHandle?.cancel()
                    btnDownloadOffline.isEnabled = false
                    tvOfflineStatus.text = getString(R.string.offline_downloading_mb_fmt, 0, 0.0)
                    offlineProgressBar.progress = 0
                    offlineProgressBar.visibility = View.VISIBLE
                    btnCancelOffline.visibility = View.VISIBLE
                    activeDownloadHandle = OfflineRegionManager.downloadAround(
                        context = this@SettingsActivity,
                        name = regionName,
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
                val found = withContext(Dispatchers.IO) { Updater.fetchNewer() }
                if (found != null) {
                    pendingRelease = found
                    updateStatus.text = getString(R.string.update_available_fmt, found.name)
                    updateBtn.text = getString(R.string.update_now_btn)
                } else {
                    updateStatus.text = getString(R.string.update_up_to_date_fmt, BuildConfig.VERSION_NAME)
                }
            }
        }
        addCard(card(null) {
            addView(updateStatus)
            addView(updateBtn)
        })

        // Sahl Union Family Card
        SahlUnionSection.buildCard(this)?.let { unionView ->
            addCard(unionView)
        }

        // Android Auto Sideloading Guide Card
        addCard(card(getString(R.string.settings_auto_title)) {
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_auto_help)
                setTextColor(pal.textSecondary)
                textSize = 13f
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
        })

        // Advanced / TomTom API Key (collapsed, masked, dedicated Save Key button)
        val apiKeyEdit = EditText(this).apply {
            setText(prefs.tomtomApiKey)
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
            addView(MaterialButton(this@SettingsActivity).apply {
                text = getString(R.string.settings_key_save)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    prefs.googlePlacesApiKey = googleKeyEdit.text.toString().trim()
                    Toast.makeText(this@SettingsActivity, R.string.settings_google_key_saved, Toast.LENGTH_SHORT).show()
                }
            })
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
                minimumHeight = dp(this@SettingsActivity, 40f)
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
                    advBody.visibility = if (expanding) View.VISIBLE else View.GONE
                    advChevron.animate().rotation(if (expanding) 180f else 0f).setDuration(180L).start()
                }
            }
            addView(headerRow)
            addView(advBody)
        })

        setContentView(root)
        refreshOfflineList(pal.textPrimary, pal.textSecondary)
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
                            addView(TextView(this@SettingsActivity).apply {
                                text = getString(R.string.offline_size_mb_fmt, mb)
                                setTextColor(mutedCol)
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
                                        OfflineRegionManager.deleteRegion(info.region) {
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

    override fun onDestroy() {
        activeDownloadHandle?.cancel()
        activeDownloadHandle = null
        super.onDestroy()
    }
}
