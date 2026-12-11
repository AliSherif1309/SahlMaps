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
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.SahlMapStyles

class SettingsActivity : AppCompatActivity() {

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
            setPadding(40, 96, 40, 64)
        }
        root.addView(col)

        col.addView(TextView(this).apply {
            text = getString(R.string.settings_title)
            setTextColor(goldCol)
            textSize = 22f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, 28)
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
            setPadding(0, 8, 0, 28)
        })

        // Map Theme
        col.addView(TextView(this).apply {
            text = getString(R.string.settings_theme_label)
            setTextColor(textCol)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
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
        val themeGroup = RadioGroup(this).apply {
            addView(rbDark)
            addView(rbLight)
            setPadding(0, 8, 0, 24)
        }
        col.addView(themeGroup)

        // Switches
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
        col.addView(swTraffic)
        col.addView(swVoice)
        col.addView(swPrayer)

        // Save button
        val saveBtn = MaterialButton(this).apply {
            text = getString(R.string.settings_save)
            setBackgroundColor(emeraldCol)
            setTextColor(textCol)
            setOnClickListener {
                prefs.tomtomApiKey = apiKeyEdit.text.toString().trim()
                prefs.mapTheme = if (rbLight.isChecked) SahlMapStyles.MapTheme.DAYLIGHT_CREAM
                    else SahlMapStyles.MapTheme.DOHA_DUSK
                prefs.showTraffic = swTraffic.isChecked
                prefs.voiceEnabled = swVoice.isChecked
                prefs.prayerEtaEnabled = swPrayer.isChecked
                Toast.makeText(this@SettingsActivity, R.string.settings_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        col.addView(saveBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 32; bottomMargin = 36 })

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
    }
}
