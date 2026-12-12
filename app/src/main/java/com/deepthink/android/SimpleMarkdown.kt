/*
 * 轻量 Markdown 渲染：AI 回复里常见的加粗、斜体、行内代码、标题、列表。
 *
 * 不引第三方库，只处理聊天里最常出现的几种；其余符号原样保留。
 */
package com.deepthink.android

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.graphics.Typeface

object SimpleMarkdown {

    /**
     * 把 markdown 文本转成带样式的富文本。
     * 支持：**加粗**、*斜体*、`行内代码`、### 标题、- 列表、1. 有序列表。
     */
    fun render(source: String): CharSequence {
        val out = SpannableStringBuilder()
        val lines = source.split('\n')
        lines.forEachIndexed { index, rawLine ->
            if (index > 0) out.append('\n')
            var line = rawLine
            // 标题：### xxx -> 加粗并去掉 #
            val heading = Regex("^#{1,6}\\s+(.*)$").find(line)
            if (heading != null) {
                val textStart = out.length
                out.append(heading.groupValues[1])
                out.setSpan(
                    StyleSpan(Typeface.BOLD), textStart, out.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                return@forEachIndexed
            }
            // 列表：- / * / 1. -> •
            line = line.replace(Regex("^\\s{0,3}[-*+]\\s+"), "• ")
                .replace(Regex("^\\s{0,3}(\\d+)\\.\\s+"), "◦ $1. ")
            appendInline(line, out)
        }
        return out
    }

    /** 处理行内格式：**粗**、*斜*、`代码` */
    private fun appendInline(line: String, out: SpannableStringBuilder) {
        var i = 0
        while (i < line.length) {
            when {
                line.startsWith("**", i) -> {
                    val end = line.indexOf("**", i + 2)
                    if (end > i + 2) {
                        val start = out.length
                        out.append(line.substring(i + 2, end))
                        out.setSpan(
                            StyleSpan(Typeface.BOLD), start, out.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        i = end + 2
                    } else {
                        out.append("**")
                        i += 2
                    }
                }
                line[i] == '`' -> {
                    val end = line.indexOf('`', i + 1)
                    if (end > i + 1) {
                        val start = out.length
                        out.append(line.substring(i + 1, end))
                        out.setSpan(
                            TypefaceSpan("monospace"), start, out.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        i = end + 1
                    } else {
                        out.append('`')
                        i++
                    }
                }
                line[i] == '*' && !line.startsWith("**", i) -> {
                    val end = line.indexOf('*', i + 1)
                    if (end > i + 1) {
                        val start = out.length
                        out.append(line.substring(i + 1, end))
                        out.setSpan(
                            StyleSpan(Typeface.ITALIC), start, out.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        i = end + 1
                    } else {
                        out.append('*')
                        i++
                    }
                }
                else -> {
                    out.append(line[i])
                    i++
                }
            }
        }
    }
}
