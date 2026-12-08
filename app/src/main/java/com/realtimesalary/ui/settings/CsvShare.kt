package com.realtimesalary.ui.settings

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把 CSV 文本写到应用缓存目录并调用系统分享面板，对应 4.5 第 4 项与 FR-16。
 *
 * 文件放在 `cacheDir/exports`，由 AndroidManifest 里的 FileProvider（authority 为
 * `${applicationId}.fileprovider`）以 content:// URI 授权给目标应用读取，
 * 不需要存储权限，符合 NFR-08 “只申请通知与前台服务相关权限”。
 */
object CsvShare {

    /** 分享面板标题。 */
    private const val CHOOSER_TITLE = "导出 CSV"

    /** 导出子目录名，与 res/xml/file_paths.xml 的 cache-path 保持一致。 */
    const val EXPORT_DIRECTORY: String = "exports"

    /**
     * 写出文件并打开系统分享面板。
     *
     * @return null 表示已成功唤起分享面板；非 null 为可直接展示的中文失败原因。
     */
    suspend fun share(context: Context, fileNamePrefix: String, content: String): String? {
        val uri = withContext(Dispatchers.IO) {
            runCatching {
                val directory = File(context.cacheDir, EXPORT_DIRECTORY)
                directory.mkdirs()
                val file = File(directory, buildFileName(fileNamePrefix))
                file.writeText(content, Charsets.UTF_8)
                FileProvider.getUriForFile(context, authority(context), file)
            }
        }
        val failure = uri.exceptionOrNull()
        if (failure != null || uri.getOrNull() == null) {
            return "导出失败：${failure?.message ?: "无法生成文件"}"
        }
        val shareUri = uri.getOrNull() ?: return "导出失败：无法生成文件"
        return withContext(Dispatchers.Main) {
            runCatching {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = MIME_CSV
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(intent, CHOOSER_TITLE)
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(chooser)
            }.exceptionOrNull()?.let { "无法打开分享面板：${it.message}" }
        }
    }

    /** FileProvider authority，必须与 AndroidManifest 中的 `${applicationId}.fileprovider` 一致。 */
    fun authority(context: Context): String = "${context.packageName}.fileprovider"

    /** 文件名前缀 + 时间戳，避免重复分享时覆盖。 */
    fun buildFileName(prefix: String): String {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))
        return "$prefix-$stamp.csv"
    }

    private const val MIME_CSV = "text/csv"
}
