package com.whitebear.emby.ui.screens.player

import java.io.File

/**
 * 起播窗口内 mpv 自己那些**网络/容器层**日志的转发策略（纯逻辑，可进单测）。
 *
 * 真机铁证：loadfile 投递成功、Surface 1920x1080、但全程没有 track-list、vo-configured=false、
 * hwdec-current=null —— 文件根本没被打开。此时唯一能回答"为什么没打开"的，是 mpv 里 stream/tls/
 * libavformat 那几层打出来的错误行；而 MpvPlayer 上一版只转发 vo/vd/vout/cplayer 四个前缀，
 * 恰好把这几层全部丢掉，日志里只剩"没有 track-list"这个结果，没有原因。
 *
 * 所以策略分两段：
 *  - **起播窗口**（loadfile 投递到首帧/END_FILE 之间）：错误/警告级一律转发，网络/容器前缀连 verbose
 *    也转发，因为 TLS 握手失败、CA 读不到、HTTP 403 这些结论只出现在 verbose 行里；
 *  - **窗口之外**：维持原来的视频输出前缀，避免一个长片把 logcat 刷成 mpv 日志。
 *
 * 每代最多 CAP_PER_OPEN 行：msg-level=all=v 是刻意打开的，一秒钟就能出几十行，不设上限会把同一次
 * 起播里真正有用的几行压掉（这是"避免刷屏"的实现，不是建议）。
 */
internal object MpvOpenLogPolicy {

    /**
     * 每代起播转发的行数上限。
     *
     * 原来是 30：真机上这 30 行**刚好停在** `vo/gpu/opengl: EGL_VERSION=1.5` 后面，把"EGL 之后到底
     * 有没有建出 GL context、有没有输出"这段唯一有用的证据截掉了 —— 等于用配额换掉结论。200 行是
     * 一个起播窗口正常输出量的两倍余量；窗口本身在出首帧/END_FILE/teardown 时关闭
     * （`MpvPlayer.closeOpenLogWindow`），所以长片不会因此刷屏。
     */
    const val CAP_PER_OPEN = 200

    /**
     * 配额的最后这么多行只留给**关键行**（[PRIORITY_KEYWORDS]）。
     *
     * 光把上限调大不够：一次失败起播里绝大部分行是进度/重试噪声，真正回答"卡在哪一层"的
     * egl/vo/hwdec 那几行往往来得晚。所以配额紧张时按优先级丢普通行，把位置留给关键行。
     */
    const val PRIORITY_RESERVE = 80

    /**
     * 配额紧张时优先保留的关键字（大小写不敏感、整行匹配，所以 `vo/gpu/opengl` 这种前缀也命中；
     * 错误级行无论含什么关键字一律算关键行）。
     */
    val PRIORITY_KEYWORDS = listOf(
        "egl",
        "gpu",
        "opengl",
        "vo/",
        "hwdec",
        "mediacodec",
        "error",
        "failed",
        "could not",
        "initialize",
    )

    /** 读回失败时的占位：和 MpvTlsPolicy 同一个口径，"读不到"不等于"空"。 */
    const val UNREAD = "读回失败"

    /** 截断行里的阶段：起播窗口只在这两种状态之一。 */
    const val STAGE_PRE_FIRST_FRAME = "尚未出首帧"
    const val STAGE_AFTER_FIRST_FRAME = "已出首帧"

    /** mpv 日志等级：数值越大越严重（fatal=60，error=40，warn=30，info=20，v=10）。 */
    const val LEVEL_ERROR = 40
    const val LEVEL_WARN = 30

    /** 日志行标签（mpv[err]= / mpv[warn]= / mpv[net]=）。 */
    const val LABEL_ERROR = "err"
    const val LABEL_WARN = "warn"
    const val LABEL_NET = "net"

    /**
     * 打不开文件时真正有话可说的前缀：TLS 握手、HTTP 状态、lavf 打开失败、容器识别失败。
     * cplayer 在里面是因为它打的是 "Failed to open …" / "EOF code: N" 这类结论行。
     */
    val NETWORK_PREFIXES = listOf(
        "stream",
        "tls",
        "http",
        "network",
        "lavf",
        "libavformat",
        "ffmpeg",
        "demux",
        "demux_lavf",
        "cplayer",
    )

    /** mpv 的前缀带子模块（ffmpeg/libavformat、vo/gpu）：判前缀只看第一段。 */
    fun prefixHead(prefix: String): String = prefix.substringBefore('/')

    fun isNetworkPrefix(prefix: String): Boolean =
        NETWORK_PREFIXES.any { it.equals(prefixHead(prefix), ignoreCase = true) }

    /** 整行是否算关键证据：错误级一律算，其余看 [PRIORITY_KEYWORDS] 命中。 */
    fun isPriority(level: Int, line: String): Boolean {
        if (level >= LEVEL_ERROR) return true
        return PRIORITY_KEYWORDS.any { line.contains(it, ignoreCase = true) }
    }

    /**
     * 这一行要不要转发；null = 不进 logcat。
     *
     * [used] 是本代已经转发的行数，配额用尽后连 error 也不再转发 —— 配额用尽本身会单独打一行（带阶段
     * 和属性读回），否则"后面还有更严重的错误"就永远看不见。
     *
     * 配额进入最后 [PRIORITY_RESERVE] 行之后只收关键行：这时候每一行都是"再丢就没了"，普通进度行
     * 让位给 egl/vo/hwdec 那几行（真机上被截掉的正是这几行）。[text] 是行内容，用于关键字匹配。
     */
    fun label(prefix: String, level: Int, used: Int, text: String = "", cap: Int = CAP_PER_OPEN): String? {
        if (used >= cap) return null
        if (used >= cap - PRIORITY_RESERVE && !isPriority(level, prefix + ": " + text)) return null
        if (level >= LEVEL_ERROR) return LABEL_ERROR
        if (level >= LEVEL_WARN) return LABEL_WARN
        if (isNetworkPrefix(prefix)) return LABEL_NET
        return null
    }

    /** 固定格式：mpv[err]=stream: HTTP error 403。 */
    fun line(label: String, prefix: String, text: String): String = "mpv[" + label + "]=" + prefix + ": " + text

    /**
     * 配额用尽那一行。**必须带上下文**：当初那版只写"配额已用尽"，于是日志里只剩"被截断了"这个事实，
     * 回答不了"截断时卡在哪一步"—— 现在把阶段和 vo-configured / hwdec-current 的读回一起写进去，
     * 即使后面的行全丢，这一行也还说得清当前处境。
     */
    fun truncatedLine(
        cap: Int = CAP_PER_OPEN,
        stage: String = STAGE_PRE_FIRST_FRAME,
        voConfigured: Boolean? = null,
        hwdecCurrent: String? = null,
    ): String = "mpv[err]=（配额用尽 " + cap.coerceAtLeast(0) + " 行，阶段=" + stage +
        " vo-configured=" + (voConfigured?.toString() ?: "null") +
        " hwdec-current=" + (hwdecCurrent?.takeIf { it.isNotBlank() } ?: UNREAD) + "）"
}

/**
 * libavformat 打不开 https 流的取证与修复策略（纯逻辑，可进单测）。
 *
 * 主假设是"mpv 这个构建没有可用的 CA 路径"：Android 的系统 CA 是
 * /system/etc/security/cacerts 下的**散装 PEM 目录**，而 ffmpeg 的 ca_file（mpv 的
 * --tls-ca-file）只接受**单文件 PEM**。目录直接写进去，OpenSSL 的
 * SSL_CTX_load_verify_locations(file, NULL) 会失败，握手随即失败，demuxer 永远打不开文件 ——
 * 表现就是"只有 track-list 缺失，没有任何别的线索"。
 *
 * 所以 MpvCaBundle 先把散装 PEM 合并成一个 bundle，再把这个 bundle 的路径交给 tls-ca-file；
 * 本对象只负责"哪几个候选值得试、日志怎么写"，不碰文件内容。
 */
internal object MpvTlsPolicy {

    const val OPT_CA_FILE = "tls-ca-file"
    const val OPT_VERIFY = "tls-verify"
    const val OPT_MSG_LEVEL = "msg-level"
    const val OPT_DEMUXER_LAVF_O = "demuxer-lavf-o"

    /** 读回不上时的占位：不许留空，"空"和"读回失败"是两个结论。 */
    const val UNREADABLE = "读回失败"
    const val NO_CA = "无（mpv 默认 CA 查找）"
    const val NO_HTTP = "未产生（流从未打开）"
    const val NO_ERROR = "无 mpv 错误行"

    /**
     * Android 系统 CA 的位置，按优先级。前两项是**目录**（Android 7 起是散装 PEM，Android 14 起
     * 挪到 conscrypt APEX），后两项是少数 ROM 才有的单文件 bundle。
     */
    val CA_SOURCES = listOf(
        "/system/etc/security/cacerts",
        "/apex/com.android.conscrypt/cacerts",
        "/system/etc/security/cacerts.pem",
        "/etc/security/cacerts.pem",
    )

    /** 一个 CA 候选的观察结果；判断只看这三个布尔量，方便单测。 */
    data class Source(val path: String, val isFile: Boolean, val isDirectory: Boolean, val readable: Boolean) {
        val usableAsFile: Boolean get() = isFile && readable
        val usableAsDirectory: Boolean get() = isDirectory && readable

        val kindText: String
            get() = when {
                usableAsFile -> "PEM 单文件"
                usableAsDirectory -> "目录"
                !readable -> "不可读"
                else -> "不存在"
            }
    }

    /** 量一个候选：路径存在与否、是文件还是目录、能不能读。IO 失败一律当"不可读"。 */
    fun describeSource(path: String): Source {
        val file = File(path)
        val exists = runCatching { file.exists() }.getOrDefault(false)
        val isFile = exists && runCatching { file.isFile }.getOrDefault(false)
        val isDirectory = exists && runCatching { file.isDirectory }.getOrDefault(false)
        val readable = exists && runCatching { file.canRead() }.getOrDefault(false)
        return Source(path, isFile, isDirectory, readable)
    }

    fun describeSources(paths: List<String> = CA_SOURCES): List<Source> = paths.map { describeSource(it) }

    /** 已经是单文件 PEM 的候选：可以直接写进 tls-ca-file。 */
    fun pickBundleFile(sources: List<Source>): String? = sources.firstOrNull { it.usableAsFile }?.path

    /** 散装 PEM 目录：合并成 bundle 之后再用（见 MpvCaBundle）。 */
    fun pickCertificateDirectories(sources: List<Source>): List<String> =
        sources.filter { it.usableAsDirectory }.map { it.path }

    fun describe(sources: List<Source>): String =
        if (sources.isEmpty()) {
            "无候选"
        } else {
            sources.joinToString(" ") { source -> source.path + "(" + source.kindText + ")" }
        }

    /**
     * 固定格式的一行：mpv 打开诊断：tls-ca-file=… tls-verify=… demuxer-lavf-o=… http 状态=… msg-level=…
     *
     * 前三项都是 mpv 侧的**读回值**（不是我们写进去的值）：写成功但读回为空 = 这个构建没有这个属性，
     * 和"写了但没生效"是两件事，必须分得开。
     */
    fun openDiagnosticLine(
        tlsCaFile: String?,
        tlsVerify: String?,
        demuxerLavfO: String?,
        httpStatus: String?,
        msgLevel: String? = null,
    ): String = "mpv 打开诊断：tls-ca-file=" + valueOrUnread(tlsCaFile) +
        " tls-verify=" + valueOrUnread(tlsVerify) +
        " demuxer-lavf-o=" + valueOrUnread(demuxerLavfO) +
        " http 状态=" + (httpStatus?.takeIf { it.isNotBlank() } ?: NO_HTTP) +
        " msg-level=" + valueOrUnread(msgLevel)

    /** CA 是否拿到的一行；bundlePath 为 null 说明只剩目录、没法直接给 mpv。 */
    fun caLine(sources: List<Source>, bundlePath: String?, certCount: Int, reused: Boolean, optionCode: Int): String =
        "libmpv CA 证书：" + describe(sources) +
            " → tls-ca-file=" + (bundlePath?.takeIf { it.isNotBlank() } ?: NO_CA) +
            "（证书=" + certCount.coerceAtLeast(0) + " 条" + (if (reused) "，复用已有 bundle" else "，本次新建") +
            " code=" + optionCode + "，0=接受）"

    /**
     * 关掉 TLS 校验的那一行（**只在诊断开关打开时出现**，绝不能默默出现）。
     *
     * 安全性影响必须写在日志里：关掉校验等于任何中间人都能替换视频流内容，或者把播放地址重定向到
     * 任意主机；这个开关只用于回答"到底是不是纯 TLS 问题"，定位完必须关掉。
     */
    fun verifyOffLine(): String =
        "TLS 校验已关闭（仅用于诊断）：tls-verify=no，" +
            "安全性影响=本次连接的证书不再校验，中间人可替换视频内容或重定向播放地址；" +
            "定位完请立即删除 " + MpvTlsDebugSwitch.FILE_NAME + " 并重启应用"

    /** 开关文件存在但构建不是 debug 时的结论行：开关不生效，且必须说出来。 */
    fun verifyOffRefusedLine(): String =
        "TLS 校验仍然打开：debug 开关 " + MpvTlsDebugSwitch.FILE_NAME +
            " 存在，但当前不是 debug 构建，拒绝关闭证书校验"

    fun valueOrUnread(value: String?): String =
        if (value == null) UNREADABLE else if (value.isBlank()) "空" else value
}

/**
 * tls-verify=no 的**唯一**入口：应用私有目录里的一个空文件。
 *
 * 为什么不做成设置项：这个开关一旦出现在用户能点到的界面上，就等于把"关掉证书校验"当成产品功能；
 * 它只是排障工具。文件放在 filesDir 下，adb shell run-as com.whitebear.emby sh -c
 * 'touch files/mpv-tls-verify.off' 可以放进去、删掉就恢复，且**只有 debug 构建**认这个文件。
 */
internal object MpvTlsDebugSwitch {

    const val FILE_NAME = "mpv-tls-verify.off"

    /** [debugBuild] 传 BuildConfig.DEBUG：release 构建永远返回 false。 */
    fun enabled(directory: File?, debugBuild: Boolean): Boolean {
        if (!debugBuild || directory == null) return false
        return runCatching { File(directory, FILE_NAME).isFile }.getOrDefault(false)
    }

    fun switchFile(directory: File?): File? = directory?.let { File(it, FILE_NAME) }
}

/**
 * mpv MPV_EVENT_END_FILE 的 reason/error 取证。
 *
 * 硬事实（用 javap 核过 dev.jdtech.mpv:libmpv:1.0.0）：MPVLib EventObserver 只声明
 * eventProperty(...) 五个重载和 event(int)，**没有任何 end-file 回调**，所以
 * mpv_event_end_file.reason / .error 这两个字段这个绑定根本不往 JVM 层交。也就是说
 * "reason=error / eof"不能从事件里读，只能从别处的证据反推：
 *
 *  - track-list/count 一直是 0 且这个句柄从没打开过文件 → 真的打不开，这是 error；
 *  - 有过 track-list 且 eof-reached=true → 正常播完，这是 eof；
 *  - 句柄开过文件、这一代还没 FILE_LOADED → mpv 给旧文件发的 STOP（换片/重建）；
 *  - 具体是什么错误，取同一代起播里捕获到的最后一条 mpv error/warn 行（libavformat 的打开失败、
 *    TLS 握手失败、HTTP 4xx 都在那里，见 MpvOpenLogPolicy）。
 *
 * 结论必须标明是推断：把推断当事实写进日志，下一轮就会照着错的前提排查。
 */
internal object MpvEndFileEvidence {

    const val REASON_EOF = "eof"
    const val REASON_ERROR = "error"
    const val REASON_STOP = "stop"
    const val INFERRED = "(推断)"

    /**
     * [fileLoaded] 是"这一代"，[everFileLoaded] 是"这个句柄上曾经打开过文件"。两者都要：
     * 换片时 mpv 会给旧文件发一个 END_FILE（reason=STOP），此时这一代当然还没 FILE_LOADED，
     * 但句柄上已经开过文件 —— 把它写成 error 会把正常换片污染成"打开失败"。
     */
    fun reason(fileLoaded: Boolean, trackCount: Int, eofReached: Boolean?, everFileLoaded: Boolean = true): String =
        when {
            eofReached == true -> REASON_EOF
            trackCount > 0 && fileLoaded -> REASON_EOF + INFERRED
            !everFileLoaded -> REASON_ERROR + INFERRED
            else -> REASON_STOP + INFERRED
        }

    /** 固定格式：mpv end-file：reason=… error=…（track-list=… file-loaded=… eof=… 耗时=…ms）。 */
    fun line(
        reason: String,
        error: String?,
        trackCount: Int,
        fileLoaded: Boolean,
        eofReached: Boolean?,
        elapsedMs: Long,
    ): String = "mpv end-file：reason=" + reason +
        " error=" + (error?.trim()?.takeIf { it.isNotEmpty() } ?: MpvTlsPolicy.NO_ERROR) +
        "（track-list=" + trackCount.coerceAtLeast(0) +
        " file-loaded=" + fileLoaded +
        " eof=" + (eofReached?.toString() ?: "null") +
        " 耗时=" + elapsedMs.coerceAtLeast(0L) + "ms）"

    /**
     * 从捕获到的 mpv 行里挑出"最后一条失败原因"。优先级：error 级 > warn 级 > 网络层行（仅当
     * [networkIsRelevant]，即这一代确实判成了打不开文件），同类取最后一条。
     *
     * 网络层那一档必须带条件：正常播完时 mpv 的 cplayer 状态行（"AV: 00:12:33 …"）也在那个桶里，
     * 不加条件就会把一行进度信息写成 error=，比没有更糟。
     */
    fun pickError(
        errors: List<String>,
        warnings: List<String>,
        network: List<String>,
        networkIsRelevant: Boolean = true,
    ): String? = errors.lastOrNull() ?: warnings.lastOrNull() ?: if (networkIsRelevant) network.lastOrNull() else null
}

/**
 * 把 Android 系统 CA 目录里的散装 PEM 合并成 ffmpeg 能吃的单文件 bundle。
 *
 * 这是"mpv 打不开 https"那条主假设的修复点：tls-ca-file 指向目录无效，指向单文件 PEM 有效。
 * 合并结果放在应用私有目录，已有非空文件就直接复用（系统 CA 变化后删掉即可重建）。
 */
internal object MpvCaBundle {

    const val FILE_NAME = "mpv-ca-bundle.pem"
    const val BEGIN = "-----BEGIN CERTIFICATE-----"

    /** 单个系统 CA 文件再大也不会超过这个量级；超过就是读错了东西，跳过。 */
    const val MAX_FILE_BYTES = 16L * 1024L

    /** 一个目录里最多取多少个 PEM（Android 系统目录通常 140 上下）。 */
    const val MAX_FILES = 512

    const val MAX_BUNDLE_BYTES = 4 * 1024 * 1024

    data class Result(
        val path: String,
        val certCount: Int,
        val bytes: Long,
        val reused: Boolean,
        val detail: String,
    )

    /** 已有非空 bundle 就复用；否则按 directories 顺序合并。返回 null = 没有目录可读。 */
    fun build(directories: List<File>, out: File): Result? {
        if (directories.isEmpty()) return null
        if (out.isFile && out.length() > 0L) {
            return Result(out.absolutePath, countCerts(out), out.length(), true, "复用已有 bundle")
        }
        val builder = StringBuilder()
        var files = 0
        var skipped = 0
        var certs = 0
        loop@ for (directory in directories) {
            val entries = runCatching { directory.listFiles() }.getOrNull() ?: continue
            for (entry in entries.sortedBy { it.name }) {
                if (files >= MAX_FILES || builder.length >= MAX_BUNDLE_BYTES) break@loop
                if (!runCatching { entry.isFile }.getOrDefault(false)) continue
                if (!runCatching { entry.canRead() }.getOrDefault(false)) {
                    skipped++
                    continue
                }
                val length = runCatching { entry.length() }.getOrDefault(-1L)
                if (length <= 0L || length > MAX_FILE_BYTES) {
                    skipped++
                    continue
                }
                val text = runCatching { entry.readText() }.getOrNull()
                if (text == null || !text.contains(BEGIN)) {
                    skipped++
                    continue
                }
                files++
                val block = if (text.endsWith("\n")) text else text + "\n"
                if (builder.length + block.length > MAX_BUNDLE_BYTES) break@loop
                builder.append(block)
                certs += countOccurrences(block, BEGIN)
            }
        }
        if (certs == 0) {
            return Result(out.absolutePath, 0, 0L, false, "候选目录里没有可读的 PEM（跳过 " + skipped + " 个）")
        }
        val written = runCatching {
            out.parentFile?.mkdirs()
            val tmp = File(out.parentFile, out.name + ".tmp")
            tmp.writeText(builder.toString())
            if (!tmp.renameTo(out)) {
                out.writeText(builder.toString())
                tmp.delete()
            }
            out.length()
        }.getOrNull() ?: return Result(out.absolutePath, 0, 0L, false, "写 bundle 失败")
        return Result(
            out.absolutePath,
            certs,
            written,
            false,
            "合并 " + files + " 个 PEM（跳过 " + skipped + " 个）",
        )
    }

    private fun countCerts(file: File): Int =
        runCatching { countOccurrences(file.readText(), BEGIN) }.getOrDefault(0)

    /** 不引 Regex：这里只需要数子串。 */
    fun countOccurrences(text: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var index = text.indexOf(needle)
        while (index >= 0) {
            count++
            index = text.indexOf(needle, index + needle.length)
        }
        return count
    }
}
