package com.mantis.animation.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.SeekBar
import android.widget.TextView

class FpsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.column(this).apply { setBackgroundColor(Ui.background()) }
        root.addView(Ui.button(this, "‹") { finish() })
        root.addView(Ui.label(this, "Frames per second", 24f, true))

        val dial = TextView(this).apply {
            text = "◯"
            textSize = 96f
            setTextColor(Color.parseColor("#FFE91E63"))
        }
        root.addView(dial)

        var fps = intent.getIntExtra("fps", 12).coerceIn(1, 60)
        val hint = Ui.label(this, "", 16f)
        val value = Ui.label(this, "$fps", 32f, true)
        root.addView(value)
        root.addView(hint)

        val seek = SeekBar(this).apply {
            max = 59
            progress = fps - 1
        }
        root.addView(seek)

        fun refresh() {
            value.text = "$fps"
            hint.text = "Currently you would need to draw $fps frames to make 1 second"
        }
        refresh()
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                fps = progress + 1
                refresh()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        root.addView(Ui.wideButton(this, "Next") {
            setResult(RESULT_OK, intent.putExtra("fps", fps))
            finish()
        })
        setContentView(root)
    }
}
