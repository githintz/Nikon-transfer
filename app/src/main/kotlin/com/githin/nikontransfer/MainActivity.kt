package com.githin.nikontransfer

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import com.githin.nikontransfer.ptpip.ip.PTPIP_DEFAULT_PORT

/**
 * Milestone 1 placeholder. It proves that `:ptpip-core` links into an Android build; the real
 * Compose UI arrives in Milestone 3.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(
            TextView(this).apply {
                text = "Shutterlink\n\nMilestone 1 scaffold. Use the CLI to probe your camera on port $PTPIP_DEFAULT_PORT.\nThe phone app arrives in Milestone 3."
                textSize = 18f
                setPadding(48, 96, 48, 48)
            },
        )
    }
}
