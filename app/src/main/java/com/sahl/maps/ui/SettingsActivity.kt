package com.sahl.maps.ui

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
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.sahl.maps.BuildConfig
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.OfflineRegionManager
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var offlineListContainer: LinearLayout
    private lateinit var tvOfflineStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SahlMapsApp
        val prefs = app.prefs

        val uiMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val systemDark = uiMode == Configuration.UI_MODE_NIGHT_YES
        val isDark = SahlMapStyles.resolveTheme(prefs.mapTheme, systemDark) == SahlMapStyles.MapTheme.DOHA_DUSK
        val pal = SahlUiPalette.of(this, isDark)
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

        fun card(title: String?, strokeColor: Int = pal.stroke, build: LinearLayout.() -> Unit): MaterialCardView {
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
                    cardView.strokeColor = if (sel) pal.gold else pal.stroke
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
                    c.strokeColor = if (sel) pal.gold else pal.stroke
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
                toggle(getString(R.string.settings_avoid_highways), prefs.avoidHighways) { prefs.avoidHighways = it }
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
                setPadding(0, 0, 0, dp(this@SettingsActivity, 8f))
            }
            addView(tvOfflineStatus)
            addView(MaterialButton(this@SettingsActivity).apply {
                text = getString(R.string.offline_download_btn)
                setBackgroundColor(pal.emerald)
                setTextColor(textDark)
                cornerRadius = dp(this@SettingsActivity, 14f)
                setOnClickListener {
                    val center = app.navEngine.state.value.currentLocation
                    val regionName = "Area ${"%.2f".format(center.lat)}, ${"%.2f".format(center.lon)}"
                    tvOfflineStatus.text = getString(R.string.offline_downloading_fmt, 0)
                    OfflineRegionManager.downloadAround(
                        context = this@SettingsActivity,
                        name = regionName,
                        center = center,
                        styleUrlOrJson = "https://tiles.openfreemap.org/styles/liberty",
                        onProgress = { pct ->
                            runOnUiThread { tvOfflineStatus.text = getString(R.string.offline_downloading_fmt, pct) }
                        },
                        onComplete = { ok, msg ->
                            runOnUiThread {
                                tvOfflineStatus.text = if (ok) getString(R.string.offline_saved_fmt, msg) else msg
                                refreshOfflineList(pal.textPrimary, pal.textSecondary)
                            }
                        }
                    )
                }
            })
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

    private fun refreshOfflineList(textCol: Int, mutedCol: Int) {
        OfflineRegionManager.listRegions(this) { regions ->
            runOnUiThread {
                offlineListContainer.removeAllViews()
                if (regions.isEmpty()) {
                    offlineListContainer.addView(TextView(this).apply {
                        text = getString(R.string.offline_empty)
                        setTextColor(mutedCol)
                        textSize = 12f
                    })
                    return@runOnUiThread
                }
                regions.forEach { info ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(this@SettingsActivity, 6f), 0, dp(this@SettingsActivity, 6f))
                        addView(TextView(this@SettingsActivity).apply {
                            text = info.name
                            setTextColor(textCol)
                            textSize = 13f
                        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        addView(TextView(this@SettingsActivity).apply {
                            text = getString(R.string.offline_delete)
                            setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.sahl_traffic_red))
                            textSize = 13f
                            setOnClickListener {
                                OfflineRegionManager.deleteRegion(info.region) {
                                    refreshOfflineList(textCol, mutedCol)
                                }
                            }
                        })
                    }
                    offlineListContainer.addView(row)
                }
            }
        }
    }
}
