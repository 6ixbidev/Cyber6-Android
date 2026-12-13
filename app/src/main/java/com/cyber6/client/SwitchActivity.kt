package com.cyber6.client

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** v2.1.4: notification Switch without opening the app. */
class SwitchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val main = MainActivity.instanceRef?.get()
        if (main != null) {
            main.smartSwitchFromNotification()
        } else {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction("com.cyber6.client.action.SMART_SWITCH")
                    .setFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
        }
        finish()
    }
}
