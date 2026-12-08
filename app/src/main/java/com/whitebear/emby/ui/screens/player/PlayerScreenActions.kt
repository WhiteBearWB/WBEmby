package com.whitebear.emby.ui.screens.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.media3.ui.AspectRatioFrameLayout
import com.whitebear.emby.core.net.WbLog

/**
 * A5：缩放模式 → Media3 的 resize 常量。
 *
 * 映射留在这里（而不是 [ScaleMode] 里）是因为 `AspectRatioFrameLayout` 是 AAR 里的类：纯策略那侧
 * 只回 "FIT"/"FILL"/"ZOOM" 这样的名字，才能在纯 JVM 单测里被验证；这里负责翻译成常量。
 */
internal fun exoResizeMode(mode: String): Int = when (ScaleMode.exoResizeKind(mode)) {
    "FILL" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    "ZOOM" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
}

/** A6：「复制」那一下 —— 把面板里同一份文本放进剪贴板，并留一行日志证明复制动作真的发生了。 */
internal fun copyDiagnostics(context: Context, text: String) {
    if (text.isBlank()) return
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    runCatching { manager.setPrimaryClip(ClipData.newPlainText("播放诊断", text)) }
        .onSuccess { WbLog.warn("Player", "播放诊断已复制到剪贴板（" + text.length + " 字）") }
        .onFailure { WbLog.warn("Player", "播放诊断复制失败", it) }
}

/**
 * 面板的「播放微调」段：四项设置（倍速 / 快进步长 / 画面缩放 / 音频延迟）+ 片头片尾打点与 ASS 开关。
 *
 * 每一项都同时给出两条交互，与设置页的 OptionStepper / OptionSlider 对齐：
 *  - [SheetAction.choose]（OK）：倍速与步长在档位表里循环、缩放三档一圈、音频延迟 +10ms（到头停住）；
 *  - [SheetAction.adjust]（← →）：档位表里走一格，到头停住，不循环（连按不会误跳）。
 *
 * 所有改动都**当场生效并写回 prefs**（各 setter 自己负责"写回 + 推给引擎"）。返回的是这一下的
 * 反馈文案，由面板显示，不弹全局提示。**全部落在现有面板里**（需求：不新增顶层控件）。
 */
internal fun tracksSheetActions(vm: PlayerViewModel): List<SheetAction> {
    val speed = PlaybackSpeed.label(vm.playbackSpeedPermille())
    val step = SeekStep.label(vm.seekStepSeconds())
    val scale = ScaleMode.label(vm.scaleMode())
    val delay = AudioDelayTune.label(vm.audioDelayMs())
    val marker = vm.skipMarkerSummary()
    return listOf(
        SheetAction(
            label = "倍速",
            detail = speed,
            choose = {
                val next = PlaybackSpeed.next(vm.playbackSpeedPermille())
                vm.setPlaybackSpeedPermille(next)
                "倍速 " + PlaybackSpeed.label(next)
            },
            adjust = { delta ->
                val current = vm.playbackSpeedPermille()
                val next = PlaybackSpeed.stepBy(current, delta)
                if (next == current) null else {
                    vm.setPlaybackSpeedPermille(next)
                    "倍速 " + PlaybackSpeed.label(next)
                }
            },
        ),
        SheetAction(
            label = "快进步长",
            detail = step,
            choose = { "步长 " + SeekStep.label(vm.setSeekStepSeconds(SeekStep.next(vm.seekStepSeconds()))) },
            adjust = { delta ->
                val current = vm.seekStepSeconds()
                val next = SeekStep.stepBy(current, delta)
                if (next == current) null else "步长 " + SeekStep.label(vm.setSeekStepSeconds(next))
            },
        ),
        SheetAction(
            label = "画面缩放",
            detail = scale,
            choose = {
                val next = ScaleMode.next(vm.scaleMode())
                vm.setScaleMode(next)
                "画面 " + ScaleMode.label(next)
            },
            adjust = { delta ->
                val current = ScaleMode.normalize(vm.scaleMode())
                val next = ScaleMode.stepBy(current, delta)
                if (next == current) null else {
                    vm.setScaleMode(next)
                    "画面 " + ScaleMode.label(next)
                }
            },
        ),
        SheetAction(
            label = "音频延迟",
            detail = delay,
            choose = {
                val current = vm.audioDelayMs()
                val next = AudioDelayTune.stepBy(current, 1)
                if (next == current) null else {
                    vm.setAudioDelayMs(next)
                    "音频延迟 " + AudioDelayTune.label(next)
                }
            },
            adjust = { delta ->
                val current = vm.audioDelayMs()
                val next = AudioDelayTune.stepBy(current, delta)
                if (next == current) null else {
                    vm.setAudioDelayMs(next)
                    "音频延迟 " + AudioDelayTune.label(next)
                }
            },
        ),
        SheetAction("跳过片头", if (vm.skipIntroEnabled()) "开" else "关") {
            "跳过片头 " + (if (vm.toggleSkipIntro()) "开" else "关")
        },
        SheetAction("跳过片尾", if (vm.skipOutroEnabled()) "开" else "关") {
            "跳过片尾 " + (if (vm.toggleSkipOutro()) "开" else "关")
        },
        SheetAction("ASS 增强渲染", if (vm.assEnhancedRender()) "开" else "关") {
            "ASS 增强渲染 " + (if (vm.toggleAssEnhancedRender()) "开" else "关")
        },
    )
}
