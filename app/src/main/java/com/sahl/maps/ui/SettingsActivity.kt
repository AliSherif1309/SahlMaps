package com.sahl.maps.ui

import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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

        val bg = ContextCompat.getColor(this, R.color.sahl_bg_dark)
        val cardBg = ContextCompat.getColor(this, R.color.sahl_surface_dark)
        val textCol = ContextCompat.getColor(this, R.color.sahl_text_dark)
        val mutedCol = ContextCompat.getColor(this, R.color.sahl_muted_dark)
        val goldCol = ContextCompat.getColor(this, R.color.sahl_warm_gold)
        val emeraldCol = ContextCompat.getColor(this, R.color.sahl_deep_emerald)

        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        val strokeCol = 0x40D4A359

        // Sticky top app bar (back arrow + "Settings") – insets applied below.
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(cardBg)
            elevation = dp(4f).toFloat()
        }
        val backBtn = ImageButton(this).apply {
            setImageResource(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            imageTintList = android.content.res.ColorStateList.valueOf(goldCol)
            background = null
            contentDescription = getString(R.string.settings_back)
            // abc back arrow auto-mirrors in RTL
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(48f), dp(56f)))
        topBar.addView(TextView(this).apply {
            text = getString(R.string.settings_header)
            setTextColor(goldCol)
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            clipToPadding = false
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(16f), dp(16f), dp(24f))
        }
        scroll.addView(col)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            addView(topBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }

        fun card(title: String?, strokeColor: Int = strokeCol, build: LinearLayout.() -> Unit): MaterialCardView {
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                if (title != null) addView(TextView(this@SettingsActivity).apply {
                    text = title
                    setTextColor(goldCol)
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, 0, 0, dp(6f))
                })
                build()
            }
            return MaterialCardView(this).apply {
                setCardBackgroundColor(cardBg)
                radius = dp(14f).toFloat()
                this.strokeColor = strokeColor
                strokeWidth = dp(1f)
                addView(inner)
            }
        }
        fun addCard(c: View) = col.addView(c, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12f) })
        fun radio(label: String, checked: Boolean) = RadioButton(this).apply {
            text = label
            setTextColor(textCol)
            isChecked = checked
            id = View.generateViewId()
        }
        fun toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = MaterialSwitch(this).apply {
            text = label
            setTextColor(textCol)
            isChecked = checked
            minHeight = dp(48f)
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }

        // Map Theme (auto-saved on change)
        val rbAuto = radio(getString(R.string.theme_auto), prefs.mapTheme == SahlMapStyles.MapTheme.AUTO)
        val rbDark = radio(getString(R.string.theme_doha_dusk), prefs.mapTheme == SahlMapStyles.MapTheme.DOHA_DUSK)
        val rbLight = radio(getString(R.string.theme_daylight_cream), prefs.mapTheme == SahlMapStyles.MapTheme.DAYLIGHT_CREAM)
        addCard(card(getString(R.string.settings_theme_label)) {
            addView(RadioGroup(this@SettingsActivity).apply {
                addView(rbAuto); addView(rbDark); addView(rbLight)
                setOnCheckedChangeListener { _, checkedId ->
                    prefs.mapTheme = when (checkedId) {
                        rbAuto.id -> SahlMapStyles.MapTheme.AUTO
                        rbLight.id -> SahlMapStyles.MapTheme.DAYLIGHT_CREAM
                        else -> SahlMapStyles.MapTheme.DOHA_DUSK
                    }
                }
            })
        })

        // Map Road Labels Language (auto-saved on change)
        val rbLangAuto = radio(getString(R.string.label_lang_auto), prefs.labelLanguage == MapsPrefs.LabelLanguage.AUTO)
        val rbLangAr = radio(getString(R.string.label_lang_ar), prefs.labelLanguage == MapsPrefs.LabelLanguage.ARABIC)
        val rbLangEn = radio(getString(R.string.label_lang_en), prefs.labelLanguage == MapsPrefs.LabelLanguage.ENGLISH)
        addCard(card(getString(R.string.settings_label_lang)) {
            addView(RadioGroup(this@SettingsActivity).apply {
                addView(rbLangAuto); addView(rbLangAr); addView(rbLangEn)
                setOnCheckedChangeListener { _, checkedId ->
                    prefs.labelLanguage = when (checkedId) {
                        rbLangAr.id -> MapsPrefs.LabelLanguage.ARABIC
                        rbLangEn.id -> MapsPrefs.LabelLanguage.ENGLISH
                        else -> MapsPrefs.LabelLanguage.AUTO
                    }
                }
            })
        })

        // Navigation toggles (auto-saved on change)
        addCard(card(getString(R.string.settings_section_navigation)) {
            addView(toggle(getString(R.string.settings_traffic_label), prefs.showTraffic) { prefs.showTraffic = it })
            addView(toggle(getString(R.string.settings_voice_label), prefs.voiceEnabled) { prefs.voiceEnabled = it })
            addView(toggle(getString(R.string.settings_prayer_eta_label), prefs.prayerEtaEnabled) { prefs.prayerEtaEnabled = it })
            addView(toggle(getString(R.string.settings_speed_alerts), prefs.speedAlertsEnabled) { prefs.speedAlertsEnabled = it })
            addView(toggle(getString(R.string.settings_avoid_tolls), prefs.avoidTolls) { prefs.avoidTolls = it })
            addView(toggle(getString(R.string.settings_avoid_highways), prefs.avoidHighways) { prefs.avoidHighways = it })
        })

        // Offline Maps Card
        val offlineCard = MaterialCardView(this).apply {
            setCardBackgroundColor(cardBg)
            radius = dp(14f).toFloat()
            strokeColor = strokeCol
            strokeWidth = dp(1f)
            val inner = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.offline_title)
                    setTextColor(goldCol)
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                tvOfflineStatus = TextView(this@SettingsActivity).apply {
                    text = ""
                    setTextColor(mutedCol)
                    textSize = 12f
                    setPadding(0, 6, 0, 10)
                }
                addView(tvOfflineStatus)
                addView(MaterialButton(this@SettingsActivity).apply {
                    text = getString(R.string.offline_download_btn)
                    setBackgroundColor(emeraldCol)
                    setTextColor(textCol)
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
                                    refreshOfflineList(textCol, mutedCol)
                                }
                            }
                        )
                    }
                })
                offlineListContainer = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 12, 0, 0)
                }
                addView(offlineListContainer)
            }
            addView(inner)
        }
        col.addView(offlineCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12f) })

        // In-App Auto-Updater Card
        val updateStatus = TextView(this).apply {
            text = getString(R.string.update_up_to_date_fmt, BuildConfig.VERSION_NAME)
            setTextColor(mutedCol)
            textSize = 12f
            setPadding(0, 8, 0, 8)
        }
        val updateBtn = MaterialButton(this).apply {
            text = getString(R.string.update_check_btn)
            setBackgroundColor(emeraldCol)
            setTextColor(textCol)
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
        col.addView(MaterialCardView(this).apply {
            setCardBackgroundColor(cardBg)
            radius = dp(14f).toFloat()
            strokeColor = strokeCol
            strokeWidth = dp(1f)
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
                addView(updateStatus)
                addView(updateBtn)
            })
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12f) })

        // Sahl Union Family Card
        SahlUnionSection.buildCard(this)?.let { unionView ->
            col.addView(unionView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12f) })
        }

        // Android Auto Sideloading Guide Card
        val autoCard = MaterialCardView(this).apply {
            setCardBackgroundColor(cardBg)
            radius = dp(14f).toFloat()
            strokeColor = strokeCol
            strokeWidth = dp(1f)
            val inner = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.settings_auto_title)
                    setTextColor(goldCol)
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = getString(R.string.settings_auto_help)
                    setTextColor(mutedCol)
                    textSize = 13f
                    setPadding(0, 10, 0, 0)
                })
            }
            addView(inner)
        }
        addCard(autoCard)

        // Advanced / TomTom API Key (collapsed, masked, dedicated Save Key button)
        val apiKeyEdit = EditText(this).apply {
            setText(prefs.tomtomApiKey)
            hint = getString(R.string.settings_api_key_hint)
            setTextColor(textCol)
            setHintTextColor(mutedCol)
            setBackgroundColor(bg)
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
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
                setTextColor(textCol)
                textSize = 13f
                setPadding(0, dp(8f), 0, dp(6f))
            })
            val keyRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            keyRow.addView(apiKeyEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val toggleBtn = MaterialButton(this@SettingsActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.settings_key_show)
                setTextColor(goldCol)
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
            ).apply { marginStart = dp(8f) })
            addView(keyRow)
            addView(TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_api_key_help)
                setTextColor(mutedCol)
                textSize = 12f
                setPadding(0, dp(8f), 0, dp(8f))
            })
            addView(MaterialButton(this@SettingsActivity).apply {
                text = getString(R.string.settings_key_save)
                setBackgroundColor(emeraldCol)
                setTextColor(textCol)
                setOnClickListener {
                    prefs.tomtomApiKey = apiKeyEdit.text.toString().trim()
                    Toast.makeText(this@SettingsActivity, R.string.settings_key_saved, Toast.LENGTH_SHORT).show()
                }
            })
        }
        addCard(card(null) {
            val header = TextView(this@SettingsActivity).apply {
                text = getString(R.string.settings_advanced_title)
                setTextColor(goldCol)
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                minHeight = dp(40f)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    advBody.visibility = if (advBody.visibility == View.GONE) View.VISIBLE else View.GONE
                }
            }
            addView(header)
            addView(advBody)
        })

        setContentView(root)
        refreshOfflineList(textCol, mutedCol)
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
                        setPadding(0, 8, 0, 8)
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
