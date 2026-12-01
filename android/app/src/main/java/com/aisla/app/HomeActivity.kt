package com.aisla.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aisla.core.SensorCheck
import java.util.Locale

/**
 * Home: the launcher screen. Shows whether the glove is connected and calibrated, and opens the
 * four parts of the app. It never uses the camera, and it never stops the shared glove link
 * (AppSession): the other screens keep using it.
 */
class HomeActivity : AppCompatActivity() {

    /** What the glove strip is drawn from (GloveBle + AppSession, or a test's values). */
    class GloveInfo(
        val btPermission: Boolean, val connected: Boolean, val state: String, val rateHz: Double, val calibrated: Boolean,
    )

    /** The glove strip: dot colour + words, the calibration line, and whether to offer "Allow". */
    class Strip(val level: SensorCheck.Level, val status: String, val calibration: String, val showAllow: Boolean)

    companion object {
        const val REFRESH_MS = 500L
        const val SENSOR_CHECK_CLASS = "com.aisla.app.SensorCheckActivity"

        fun strip(g: GloveInfo): Strip {
            val cal = if (g.connected && g.calibrated) "Calibrated for this session" else "Not calibrated yet"
            return when {
                !g.btPermission ->
                    Strip(SensorCheck.Level.WARN, "Bluetooth permission needed", "Allow it to connect the glove", true)
                g.connected ->
                    Strip(SensorCheck.Level.OK, "Glove connected · ${String.format(Locale.US, "%.0f", g.rateHz)} Hz", cal, false)
                g.state == "waiting for Bluetooth" ->
                    Strip(SensorCheck.Level.BAD, "Bluetooth is off", "Turn Bluetooth on to connect the glove", false)
                else ->
                    Strip(SensorCheck.Level.UNKNOWN, "Looking for the glove…", "Switch the glove on and keep it near the phone", false)
            }
        }
    }

    private lateinit var glove: GloveBle
    private lateinit var gloveDot: View
    private lateinit var gloveStatus: TextView
    private lateinit var gloveCal: TextView
    private lateinit var gloveAllow: View
    private val ui = Handler(Looper.getMainLooper())

    /** Tests only: draw the glove strip from these values instead of the real glove. */
    @VisibleForTesting
    internal var testGlove: GloveInfo? = null
        set(v) {
            field = v
            refreshGlove()
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res.values.any { !it }) {
                Toast.makeText(this, "Not allowed. You can allow it in Android Settings > Apps > AISL-A > Permissions.",
                    Toast.LENGTH_LONG).show()
            }
            if (hasBluetoothPermission()) glove.start()
            refreshGlove()
        }

    private val ticker = object : Runnable {
        override fun run() {
            refreshGlove()
            ui.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        Ui.applySystemBarInsets(findViewById(R.id.homeRoot))
        glove = AppSession.glove(this)   // one BLE connection for the whole app
        gloveDot = findViewById(R.id.homeGloveDot)
        gloveStatus = findViewById(R.id.homeGloveStatus)
        gloveCal = findViewById(R.id.homeGloveCal)
        gloveAllow = findViewById(R.id.homeGloveAllow)
        gloveAllow.setOnClickListener { permissionLauncher.launch(bluetoothPermissions().toTypedArray()) }

        entry(R.id.homeCardTranslate, "Translate / test a model", "Recognise signs with the camera and the glove") {
            startActivity(Intent(this, InferenceActivity::class.java))
        }
        entry(R.id.homeCardSensors, "Sensor check", "Test each glove sensor and the camera") {
            // by name, so this file does not depend on the class
            startActivity(Intent().setClassName(this, SENSOR_CHECK_CLASS))
        }
        entry(R.id.homeCardRecord, "Record data", "Collect training takes") {
            startActivity(Intent(this, MainActivity::class.java))
        }
        entry(R.id.homeCardT5, "Gloss to sentence", "Turn sign words into a sentence, no glove needed") {
            startActivity(Intent(this, T5Activity::class.java))
        }

        findViewById<TextView>(R.id.homeVersion).text = "Version ${BuildConfig.VERSION_NAME}"
    }

    private fun entry(id: Int, title: String, description: String, open: () -> Unit) {
        val card = findViewById<View>(id)
        card.findViewById<TextView>(R.id.homeEntryTitle).text = title
        card.findViewById<TextView>(R.id.homeEntryDesc).text = description
        card.contentDescription = "$title. $description"
        card.setOnClickListener { open() }
    }

    override fun onStart() {
        super.onStart()
        // only when Bluetooth is already allowed; otherwise the strip offers the Allow button
        if (hasBluetoothPermission()) glove.start()   // no-op if it is already running
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        ui.removeCallbacks(ticker)   // the glove link itself stays up
    }

    private fun bluetoothPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasBluetoothPermission() =
        bluetoothPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    private fun refreshGlove() {
        if (!::gloveStatus.isInitialized) return
        val g = testGlove ?: GloveInfo(
            hasBluetoothPermission(), glove.connected, glove.state, glove.rateHz(), AppSession.flexCalValid(glove),
        )
        val s = strip(g)
        if (gloveStatus.text.toString() != s.status) gloveStatus.text = s.status
        if (gloveCal.text.toString() != s.calibration) gloveCal.text = s.calibration
        gloveDot.backgroundTintList = ColorStateList.valueOf(Ui.levelColor(this, s.level))
        gloveAllow.visibility = if (s.showAllow) View.VISIBLE else View.GONE
    }
}
