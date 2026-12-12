package com.qoder.tangping.data

import android.content.Context
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 手动备份 / 恢复：通过系统的文件选择器读写 JSON，不申请任何存储权限 */
object Backup {
    fun export(context: Context, uri: Uri, data: AppData): Boolean {
        return try {
            val bytes = Store.encode(data).toByteArray(Charsets.UTF_8)
            // v4.1.2：空内容绝不落盘（避免留下 0 字节「假备份」）；写完 flush 确保落地
            if (bytes.isEmpty()) return false
            val out = context.contentResolver.openOutputStream(uri)
            out?.use {
                it.write(bytes)
                it.flush()
            }
            out != null
        } catch (e: Exception) {
            false
        }
    }

    fun import(context: Context, uri: Uri): AppData? = try {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val text = input.use { it.readBytes().toString(Charsets.UTF_8) }
        Store.decodeBackup(text)
    } catch (e: Exception) {
        null
    }

    fun suggestedFileName(prefix: String = "tangping-backup"): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "$prefix-$stamp.json"
    }
}
