package com.whitebear.emby.core.data.impl

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 备份写在 `filesDir/backups/` 下；res/xml/wb_backup_paths.xml 里声明同一串路径给 FileProvider。 */
const val BACKUP_DIR = "backups"

/** 导入时的硬上限：配置文件是几百行 JSON，1 MiB 已经富余十倍，超过就是选错文件了。 */
private const val MAX_BACKUP_BYTES = 1 shl 20

private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

/**
 * D5 的文件那一半：把 [ConfigBackup] 落到 app 私有目录、把选中的文件读回来、把它分享出去。
 *
 * 只有这一层碰 Android API；文件结构与版本校验全在 [BackupCodec]（纯 JVM，可单测）。
 *
 * 私有目录的路径用户点不开，所以导出之后必须把绝对路径显示出来；真要拿到手机外，走
 * [shareIntent]（FileProvider 授权的 content:// + ACTION_SEND）。
 */
class ConfigBackupFiles(private val context: Context) {

    private fun dir(): File = File(context.filesDir, BACKUP_DIR).apply { mkdirs() }

    /**
     * 写一份备份并返回文件。同名（同一秒导出两次）时追加 -2、-3，绝不覆盖上一份 ——
     * 用户刚导出的那份可能正是他要留着的那份。
     */
    fun write(backup: ConfigBackup): File {
        val base = "wbemby-backup-" + STAMP.format(LocalDateTime.now())
        var file = File(dir(), "$base.json")
        var suffix = 2
        while (file.exists()) {
            file = File(dir(), "$base-$suffix.json")
            suffix++
        }
        file.writeText(BackupCodec.encode(backup, System.currentTimeMillis(), appVersion()))
        return file
    }

    /** 最近一次导出的文件（没有就是 null）。 */
    fun lastExport(): File? =
        dir().listFiles { f -> f.isFile && f.name.endsWith(".json") }?.maxByOrNull { it.lastModified() }

    /** 从文件选择器给的 URI 读文本；超过 [MAX_BACKUP_BYTES] 直接拒绝，不去赌内存。 */
    fun read(uri: Uri): String {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("打不开这个文件")
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_BACKUP_BYTES) throw IOException("配置文件过大（上限 1 MiB）")
                out.write(buffer, 0, read)
            }
            return out.toString("UTF-8")
        }
    }

    /** 分享意图：FileProvider 把私有文件变成一个临时可读的 content:// URI，选中哪个应用就授给哪个。 */
    fun shareIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "分享配置备份").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun appVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty()
}
