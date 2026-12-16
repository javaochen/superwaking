package com.superwaking

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Rect
import android.widget.TextView

internal class WakePromptReader(private val activity: Activity) {
    private val prompts = WakePrompt.load(activity.resources)
    private var dialog: AlertDialog? = null
    private var page = 0

    fun open(title: String? = null) {
        val selected = prompts.indexOfFirst { it.title == title }
        if (selected >= 0) showPage(selected) else showDirectory()
    }

    fun close() {
        dialog?.dismiss()
        dialog = null
    }

    private fun showDirectory() {
        close()
        dialog = AlertDialog.Builder(activity)
            .setTitle("起床提示目录")
            .setSingleChoiceItems(prompts.map { it.title }.toTypedArray(), page) { _, selected ->
                showPage(selected)
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showPage(index: Int) {
        close()
        page = index
        val reader = AlertDialog.Builder(activity)
            .setTitle(prompts[index].title)
            .setMessage("")
            .setNegativeButton("上一篇", null)
            .setPositiveButton("下一篇", null)
            .setNeutralButton("目录", null)
            .create()
        reader.setOnShowListener {
            val previous = reader.getButton(AlertDialog.BUTTON_NEGATIVE)
            val next = reader.getButton(AlertDialog.BUTTON_POSITIVE)
            fun render() {
                val prompt = prompts[page]
                reader.setTitle("${prompt.title}  ${page + 1}/${prompts.size}")
                reader.setMessage("${prompt.action}\n\n${prompt.body}")
                previous.isEnabled = page > 0
                next.isEnabled = page < prompts.lastIndex
                reader.findViewById<TextView>(android.R.id.message)?.let { message ->
                    message.post {
                        message.requestRectangleOnScreen(Rect(0, 0, message.width, message.lineHeight), true)
                    }
                }
            }
            previous.setOnClickListener {
                page--
                render()
            }
            next.setOnClickListener {
                page++
                render()
            }
            reader.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showDirectory() }
            render()
        }
        dialog = reader
        reader.show()
    }
}
