package com.motionsalt.agent.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle

object TermuxResultBus {
    @Volatile
    private var listener: ((Bundle?) -> Unit)? = null

    fun setListener(cb: ((Bundle?) -> Unit)?) {
        listener = cb
    }

    fun dispatch(bundle: Bundle?) {
        listener?.invoke(bundle)
    }
}

class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val resultBundle = intent.getBundleExtra("result") ?: intent.extras
        TermuxResultBus.dispatch(resultBundle)
    }
}
