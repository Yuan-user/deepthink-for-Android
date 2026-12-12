/*
 * 自定义背景图：从相册选一张图，复制到应用私有目录，用它对整个界面做背景。
 *
 * 为了文字可读，背景图会做模糊处理，并且窗口颜色会带一点透明度。
 */
package com.deepthink.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File

object BackgroundImage {

    private const val TAG = "BackgroundImage"
    private const val FILE_NAME = "background.jpg"

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun exists(context: Context): Boolean = file(context).exists()

    /** 把用户选的图片复制进应用私有目录（同时压缩，避免体积过大）。 */
    fun importFrom(context: Context, uri: Uri): Boolean {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return false
            // 先读尺寸，做一次下采样，防止超大图吃内存
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            input.use { BitmapFactory.decodeStream(it, null, options) }
            input.close()

            val target = 2048
            var sample = 1
            while (options.outWidth / sample > target || options.outHeight / sample > target) {
                sample *= 2
            }
            val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            } ?: return false

            file(context).outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            bitmap.recycle()
            true
        } catch (e: Exception) {
            Log.w(TAG, "import failed", e)
            false
        }
    }

    fun remove(context: Context) {
        file(context).delete()
    }

    /** 读取背景图；文件不存在返回 null。 */
    fun load(context: Context): Bitmap? = try {
        val f = file(context)
        if (!f.exists()) null else BitmapFactory.decodeFile(f.path)
    } catch (e: Exception) {
        null
    }
}
