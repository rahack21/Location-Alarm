package com.jaagostop

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/** Full-screen alarm jo lock screen ke upar bhi dikhta hai. */
class AlarmActivity : AppCompatActivity() {

    private val listener: () -> Unit = {
        runOnUiThread { if (!TripState.alarmOn) finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_alarm)
        show(intent)

        findViewById<MaterialButton>(R.id.alarmStop).setOnClickListener {
            TrackingService.send(this, TrackingService.ACTION_STOP_ALARM)
            finish()
        }
        // back se alarm band na ho — button dabana zaroori
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {}
        })
    }

    @Suppress("DEPRECATION")
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    private fun show(i: Intent?) {
        val title = i?.getStringExtra("title") ?: TripState.alarmTitle.ifEmpty { "Your stop is here!" }
        val msg = i?.getStringExtra("msg") ?: TripState.alarmMsg
        findViewById<TextView>(R.id.alarmTitle).text = title
        findViewById<TextView>(R.id.alarmMsg).text = msg
    }

    override fun onStart() {
        super.onStart()
        TripState.addListener(listener)
        if (!TripState.alarmOn && !TripState.active) finish()
    }

    override fun onStop() {
        TripState.removeListener(listener)
        super.onStop()
    }
}
