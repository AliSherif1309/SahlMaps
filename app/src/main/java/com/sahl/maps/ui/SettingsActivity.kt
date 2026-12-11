package com.sahl.maps.ui

import android.os.Bundle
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

        val root = ScrollView(this).apply { setBackgroundColor(bg) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 96, 40, 72)
        }
        root.addView(col)

        col.addView(TextView(this).apply {
            text = getString(R.string.settings_title)
            setTextColor(goldCol)
            textSize = 22f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 24)
        })

        // TomTom API Key
        col.addView(TextView(this).apply {
            text = getString(R.string.settings_api_key_label)
            setTextColor(textCol)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val apiKeyEdit = EditText(this).apply {
            setText(prefs.tomtomApiKey)
            hint = getString(R.string.settings_api_key_hint)
            setTextColor(textCol)
            setHintTextColor(mutedCol)
            setBackgroundColor(cardBg)
            setPadding(24, 24, 24, 24)
        }
        col.addView(apiKeyEdit)
        col.addView(TextView(this).apply {
            text = getString(R.string.settings_api_key_help)
            setTextColor(mutedCol)
            textSize = 12f
            setPadding(0, 8, 0, 24)
        })

        // Map Theme
        col.addView(TextView(this).apply {
            text = getString(R.string.settings_theme_label)
            setTextColor(textCol)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val rbAuto = RadioButton(this).apply {
            text = getString(R.string.theme_auto)
            setTextColor(textCol)
            isChecked = prefs.mapTheme == SahlMapStyles.MapTheme.AUTO
        }
        val rbDark = RadioButton(this).apply {
            text = getString(R.string.theme_doha_dusk)
            setTextColor(textCol)
            isChecked = prefs.mapTheme == SahlMapStyles.MapTheme.DOHA_DUSK
        }
        val rbLight = RadioButton(this).apply {
            text = getString(R.string.theme_daylight_cream)
            setTextColor(textCol)
            isChecked = prefs.mapTheme == SahlMapStyles.MapTheme.DAYLIGHT_CREAM
        }
        col.addView(RadioGroup(this).apply {
            addView(rbAuto)
            addView(rbDark)
            addView(rbLight)
            setPadding(0, 6, 0, 20)
        })

        // Map Road Labels Language
        col.addView(TextView(this).apply {
            text = getString(R.string.settings_label_lang)
            setTextColor(textCol)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val rbLangAuto = RadioButton(this).apply {
            text = getString(R.string.label_lang_auto)
            setTextColor(textCol)
            isChecked = prefs.labelLanguage == MapsPrefs.LabelLanguage.AUTO
        }
        val rbLangAr = RadioButton(this).apply {
            text = getString(R.string.label_lang_ar)
            setTextColor(textCol)
            isChecked = prefs.labelLanguage == MapsPrefs.LabelLanguage.ARABIC
        }
        val rbLangEn = RadioButton(this).apply {
            text = getString(R.string.label_lang_en)
            setTextColor(textCol)
            isChecked = prefs.labelLanguage == MapsPrefs.LabelLanguage.ENGLISH
        }
        col.addView(RadioGroup(this).apply {
            addView(rbLangAuto)
            addView(rbLangAr)
            addView(rbLangEn)
            setPadding(0, 6, 0, 20)
        })

        // Navigation & Route Switches
        val swTraffic = MaterialSwitch(this).apply {
            text = getString(R.string.settings_traffic_label)
            setTextColor(textCol)
            isChecked = prefs.showTraffic
        }
        val swVoice = MaterialSwitch(this).apply {
            text = getString(R.string.settings_voice_label)
            setTextColor(textCol)
            isChecked = prefs.voiceEnabled
        }
        val swPrayer = MaterialSwitch(this).apply {
            text = getString(R.string.settings_prayer_eta_label)
            setTextColor(textCol)
            isChecked = prefs.prayerEtaEnabled
        }
        val swSpeedAlerts = MaterialSwitch(this).apply {
            text = getString(R.string.settings_speed_alerts)
            setTextColor(textCol)
            isChecked = prefs.speedAlertsEnabled
        }
        val swAvoidTolls = MaterialSwitch(this).apply {
            text = getString(R.string.settings_avoid_tolls)
            setTextColor(textCol)
            isChecked = prefs.avoidTolls
        }
        val swAvoidHighways = MaterialSwitch(this).apply {
            text = getString(R.string.settings_avoid_highways)
            setTextColor(textCol)
            isChecked = prefs.avoidHighways
        }
        col.addView(swTraffic)
        col.addView(swVoice)
        col.addView(swPrayer)
        col.addView(swSpeedAlerts)
        col.addView(swAvoidTolls)
        col.addView(swAvoidHighways)

        // Save button
        val saveBtn = MaterialButton(this).apply {
            text = getString(R.string.settings_save)
            setBackgroundColor(emeraldCol)
            setTextColor(textCol)
            setOnClickListener {
                prefs.tomtomApiKey = apiKeyEdit.text.toString().trim()
                prefs.mapTheme = when {
                    rbAuto.isChecked -> SahlMapStyles.MapTheme.AUTO
                    rbLight.isChecked -> SahlMapStyles.MapTheme.DAYLIGHT_CREAM
                    else -> SahlMapStyles.MapTheme.DOHA_DUSK
                }
                prefs.labelLanguage = when {
                    rbLangAr.isChecked -> MapsPrefs.LabelLanguage.ARABIC
                    rbLangEn.isChecked -> MapsPrefs.LabelLanguage.ENGLISH
                    else -> MapsPrefs.LabelLanguage.AUTO
                }
                prefs.showTraffic = swTraffic.isChecked
                prefs.voiceEnabled = swVoice.isChecked
                prefs.prayerEtaEnabled = swPrayer.isChecked
                prefs.speedAlertsEnabled = swSpeedAlerts.isChecked
                prefs.avoidTolls = swAvoidTolls.isChecked
                prefs.avoidHighways = swAvoidHighways.isChecked
                Toast.makeText(this@SettingsActivity, R.string.settings_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        col.addView(saveBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 28; bottomMargin = 28 })

        // Offline Maps Card
        val offlineCard = MaterialCardView(this).apply {
            setCardBackgroundColor(cardBg)
            radius = 28f
            strokeColor = 0x40D4A359
            strokeWidth = 2
            val inner = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 28, 32, 28)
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
        ).apply { bottomMargin = 24 })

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
            radius = 28f
            strokeColor = 0x40D4A359
            strokeWidth = 2
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 24, 32, 24)
                addView(updateStatus)
                addView(updateBtn)
            })
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 24 })

        // Sahl Union Family Card
        SahlUnionSection.buildCard(this)?.let { unionView ->
            col.addView(unionView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 24 })
        }

        // Android Auto Sideloading Guide Card
        val autoCard = MaterialCardView(this).apply {
            setCardBackgroundColor(cardBg)
            radius = 28f
            strokeColor = goldCol
            strokeWidth = 2
            val inner = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 28, 32, 28)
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
        col.addView(autoCard)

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
