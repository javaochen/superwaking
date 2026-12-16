package com.superwaking

import android.content.res.Resources

internal data class WakePrompt(val title: String, val action: String, val body: String) {
    companion object {
        fun load(resources: Resources): List<WakePrompt> =
            resources.getStringArray(R.array.wake_prompts).map(::parse)

        fun parse(entry: String): WakePrompt {
            val (title, action, body) = entry.split('\n', limit = 3)
            return WakePrompt(title, action, body.trimStart('\n'))
        }
    }
}
