package com.superwaking

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** “放宽约束”动作统一用的长口令确认弹窗：输错不关窗、不清空，指出第一个不一致的字。 */
object Passphrase {

    fun require(activity: Activity, title: String, message: String, onOk: () -> Unit) {
        val target = Store(activity).closeParagraph
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val input = EditText(activity).apply {
            hint = "逐字输入上面的长口令"
            isLongClickable = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 6
        }
        val err = TextView(activity).apply {
            setTextColor(0xFFD32F2F.toInt())
            textSize = 13f
            setPadding(dp(4), dp(6), dp(4), 0)
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
            addView(err)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage("$message\n\n$target")
            .setView(box)
            .setPositiveButton("确认", null)
            .setNegativeButton("算了", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val typed = norm(input.text.toString())
                val wanted = norm(target)
                if (typed == wanted) {
                    dialog.dismiss()
                    onOk()
                } else {
                    val at = firstDiff(typed, wanted)
                    if (typed.isNotEmpty()) input.setSelection(at.coerceIn(0, input.length()))
                    err.text = mismatchHint(typed, wanted, at)
                }
            }
        }
        dialog.show()
    }

    private fun firstDiff(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    private fun mismatchHint(typed: String, target: String, at: Int): String = when {
        typed.isEmpty() -> "还没有输入"
        at == typed.length && typed.length < target.length ->
            "已输入 ${typed.length}/${target.length} 字，继续"
        at == target.length && typed.length > target.length ->
            "已输入 ${typed.length} 字，比口令多 ${typed.length - target.length} 字"
        else -> "从第 ${at + 1} 个字开始不一致（已输入 ${typed.length}/${target.length} 字）"
    }

    private fun norm(s: String) = s.replace(Regex("\\s+"), "").trim()
}
