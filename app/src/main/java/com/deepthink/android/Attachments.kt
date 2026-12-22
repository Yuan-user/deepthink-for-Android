/*
 * 提问附件：从相册选图、从系统文件管理器选文件，复制到应用私有目录。
 *
 * 附件以「存储的文件名」记录在会话里，不依赖临时 content:// 授权，
 * 所以重启 App 后仍能在对话里显示、可以移除。
 */
package com.deepthink.android

import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

data class AttachmentInfo(
    val storedName: String,
    val displayName: String,
    val size: Long,
    val mime: String? = null,
)

object Attachments {

    private const val TAG = "Attachments"

    /** 图片最长边（再大就缩，既省存储也省请求体）。 */
    private const val IMAGE_MAX_EDGE = 1280
    private const val IMAGE_JPEG_QUALITY = 78
    /** 发给模型的图片字节上限；超过就只提示「有图但太大」 */
    const val IMAGE_AI_BYTES = 4 * 1024 * 1024
    /** 文件大小上限 */
    const val FILE_MAX_BYTES = 20L * 1024 * 1024
    /** 发给模型的单个文件文本上限 */
    const val FILE_AI_CHARS = 24_000

    fun dir(context: Context): File = File(context.filesDir, "attachments").apply { mkdirs() }

    fun file(context: Context, storedName: String): File = File(dir(context), storedName)

    fun exists(context: Context, storedName: String): Boolean = file(context, storedName).exists()

    /** 展示用名字：去掉存储前缀「xxxxxxxx_」。 */
    fun displayName(storedName: String): String =
        storedName.substringAfter('_', storedName)

    /** 导入图片：解成 Bitmap → 最长边缩到 1280 → 存 JPEG。 */
    fun importImage(context: Context, uri: Uri): AttachmentInfo? {
        return try {
            var bitmap: Bitmap? = null
            if (Build.VERSION.SDK_INT >= 28) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    if (w > IMAGE_MAX_EDGE || h > IMAGE_MAX_EDGE) {
                        val scale = IMAGE_MAX_EDGE.toFloat() / maxOf(w, h)
                        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    }
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                while (bounds.outWidth / sample > IMAGE_MAX_EDGE || bounds.outHeight / sample > IMAGE_MAX_EDGE) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }
            val bmp = bitmap ?: return null
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, out)
            bmp.recycle()
            val name = "img_${shortId()}.jpg"
            file(context, name).writeBytes(out.toByteArray())
            AttachmentInfo(storedName = name, displayName = name, size = out.size().toLong(), mime = "image/jpeg")
        } catch (e: Exception) {
            Log.w(TAG, "import image failed", e)
            null
        }
    }

    /** 导入文件：复制原始字节（保留原文件名展示）。 */
    fun importFile(context: Context, uri: Uri): AttachmentInfo? {
        return try {
            val original = queryDisplayName(context, uri) ?: "file_${shortId()}"
            val safe = sanitize(original)
            val storedName = "${shortId()}_$safe"
            val dest = file(context, storedName)
            var copied = 0L
            var tooBig = false
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { inp ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        copied += n
                        if (copied > FILE_MAX_BYTES) {
                            tooBig = true
                            break
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (tooBig) {
                dest.delete()
                return null
            }
            val mime = try { context.contentResolver.getType(uri) } catch (e: Exception) { null }
            AttachmentInfo(storedName = storedName, displayName = safe, size = copied, mime = mime)
        } catch (e: Exception) {
            Log.w(TAG, "import file failed", e)
            null
        }
    }

    fun remove(context: Context, storedName: String) {
        try {
            file(context, storedName).delete()
        } catch (e: Exception) {
            // 忽略
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        var cursor: Cursor? = null
        try {
            cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0)
        } catch (e: Exception) {
            // 忽略
        } finally {
            cursor?.close()
        }
        return null
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|\x00-\x1f]"""), "_").take(80).ifBlank { "file_${shortId()}" }

    private fun shortId(): String = UUID.randomUUID().toString().replace("-", "").take(8)

    fun imageMime(storedName: String): String = when (storedName.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> "image/jpeg"
    }

    /** 读取图片字节（太大 / 不存在时返回 null）。 */
    fun imageBytes(context: Context, storedName: String): ByteArray? = try {
        val f = file(context, storedName)
        if (!f.exists() || f.length() > IMAGE_AI_BYTES) null else f.readBytes()
    } catch (e: Exception) {
        null
    }

    /** 图片解码（缩略显示用）。 */
    fun decodeImage(context: Context, storedName: String, maxEdge: Int = 900): Bitmap? = try {
        val f = file(context, storedName)
        if (!f.exists()) null else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxEdge || bounds.outHeight / sample > maxEdge) sample *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    } catch (e: Exception) {
        null
    }

    /** 文件内容转成文本块（文本类直接读，二进制给个说明）。 */
    fun fileText(context: Context, storedName: String): String {
        val name = displayName(storedName)
        val f = file(context, storedName)
        if (!f.exists()) return "【文件：$name（已不存在）】"
        val head = readHead(f, 4096)
        val binary = head.any { it == 0.toByte() } || head.count { it < 0x09.toByte() } > 32
        if (binary) return "【文件：$name（二进制，${f.length()} 字节）】"
        val text = try {
            f.bufferedReader(Charsets.UTF_8).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                while (sb.length < FILE_AI_CHARS) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
        } catch (e: Exception) {
            return "【文件：$name（读取失败）】"
        }
        val clipped = if (f.length() > FILE_AI_CHARS) text.take(FILE_AI_CHARS) + "\n…（内容过长已截断）" else text
        return "【文件：$name】\n$clipped"
    }

    private fun readHead(f: File, count: Int): ByteArray = try {
        f.inputStream().use { input ->
            val buf = ByteArray(count)
            val n = input.read(buf)
            if (n <= 0) ByteArray(0) else buf.copyOf(n)
        }
    } catch (e: Exception) {
        ByteArray(0)
    }

    /** 给 OpenAI / 兼容接口：content 为纯文本或 content parts 数组。 */
    fun openAiContent(context: Context, text: String, images: List<String>): Any {
        if (images.isEmpty()) return text
        val parts = JSONArray()
        for (img in images.take(4)) {
            val bytes = imageBytes(context, img)
            if (bytes != null) {
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                parts.put(JSONObject().put("type", "image_url").put(
                    "image_url", JSONObject().put("url", "data:${imageMime(img)};base64,$b64")
                ))
            } else {
                parts.put(JSONObject().put("type", "text")
                    .put("text", "【图片 ${displayName(img)} 太大，未随请求发送】"))
            }
        }
        parts.put(JSONObject().put("type", "text").put("text", text))
        return parts
    }

    /** 给 Anthropic：content blocks。 */
    fun anthropicContent(context: Context, text: String, images: List<String>): Any {
        if (images.isEmpty()) return text
        val parts = JSONArray()
        for (img in images.take(4)) {
            val bytes = imageBytes(context, img)
            if (bytes != null) {
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                parts.put(JSONObject().put("type", "image").put(
                    "source", JSONObject().put("type", "base64")
                        .put("media_type", imageMime(img)).put("data", b64)
                ))
            } else {
                parts.put(JSONObject().put("type", "text")
                    .put("text", "【图片 ${displayName(img)} 太大，未随请求发送】"))
            }
        }
        parts.put(JSONObject().put("type", "text").put("text", text))
        return parts
    }

    /** 给 Responses API：input content parts。 */
    fun responsesContent(context: Context, text: String, images: List<String>): Any {
        if (images.isEmpty()) return text
        val parts = JSONArray()
        parts.put(JSONObject().put("type", "input_text").put("text", text))
        for (img in images.take(4)) {
            val bytes = imageBytes(context, img)
            if (bytes != null) {
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                parts.put(JSONObject().put("type", "input_image")
                    .put("image_url", "data:${imageMime(img)};base64,$b64"))
            } else {
                parts.put(JSONObject().put("type", "input_text")
                    .put("text", "【图片 ${displayName(img)} 太大，未随请求发送】"))
            }
        }
        return parts
    }

    /** 问题正文 + 附件说明拼成纯文本上下文（DeepSeek / 公益版 / 任务都能用）。 */
    fun textWithAttachments(context: Context, question: String, images: List<String>, files: List<String>): String {
        val sb = StringBuilder()
        sb.append(question)
        if (images.isNotEmpty()) {
            sb.append("\n\n【用户附带了 ${images.size} 张图片：")
            sb.append(images.joinToString("、") { displayName(it) }).append("】")
        }
        for (f in files) {
            sb.append("\n\n").append(fileText(context, f))
        }
        return sb.toString()
    }
}
