package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.ui.screens.player.EngineLadder.ENGINE_EXO
import com.whitebear.emby.ui.screens.player.EngineLadder.ENGINE_MPV
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 引擎判定阶梯的优先级回归：**ASS 路由 > 用户强制引擎 > 默认 ExoPlayer > mpv 能力兜底**。
 *
 * 两条顺序都是真机教训，各被改回去过一次：
 *  - "ASS 路由 > 用户强制引擎"：用户手动把引擎设成 ExoPlayer，播 ASS 字幕的片源只剩光秃秃的文字、
 *    没有排版（media3 的 SsaParser 只留文字和基础样式，libass 才还原排版/特效）；
 *  - "默认 ExoPlayer"：同一条 deep link 上 ExoPlayer prepare→首帧 2848ms/5244ms，内置 mpv 软解
 *    loadfile→首帧 4707ms —— 默认回 mpv 等于每场起播白扔两秒。
 * 顺序被重排时这个测试先红。
 */
class EngineLadderTest {

    private fun decide(
        assRouted: Boolean = false,
        audioUnplayable: Boolean = false,
        forcedEngine: String? = null,
        mpvFallbackUsed: Boolean = false,
        mpvSupportedNow: Boolean? = true,
    ) = EngineLadder.decide(
        assRouted = assRouted,
        audioUnplayable = audioUnplayable,
        forcedEngine = forcedEngine,
        mpvFallbackUsed = mpvFallbackUsed,
        mpvSupportedNow = mpvSupportedNow,
        supportStamp = "stamp1",
    )

    @Test
    fun `the ASS route beats a forced EXOPLAYER pref`() {
        // 1 级 > 2 级：用户强制 ExoPlayer 也要让 ASS 字幕走 libass，标题就是这一行的意思。
        assertEquals(ENGINE_MPV to EngineLadder.REASON_ASS, decide(assRouted = true, forcedEngine = ENGINE_EXO))
    }

    @Test
    fun `the ASS route also beats a forced MPV pref without claiming the pref chose it`() {
        // 选 MPV 时结果一样，但原因必须仍是 ASS：否则日志会把"强制 MPV"和"ASS 抢过来的"混成一句。
        assertEquals(ENGINE_MPV to EngineLadder.REASON_ASS, decide(assRouted = true, forcedEngine = ENGINE_MPV))
    }

    @Test
    fun `a forced EXOPLAYER pref still wins when the subtitle is not ASS`() {
        // 没有 ASS 路由时强制引擎照旧生效：非 ASS 片源不许被误触发切到 mpv。
        assertEquals(ENGINE_EXO to "enginePref=EXOPLAYER（用户显式选择）", decide(forcedEngine = ENGINE_EXO))
    }

    @Test
    fun `nothing decodable on this device hands the item to mpv`() {
        // A：一条音轨都解不了 —— ExoPlayer 只会静音播（真机症状"提示音频格式设备不支持、没声音"），
        // 这一场交给 mpv 软解。默认引擎本身没变：下面那条"默认是 ExoPlayer"照样成立。
        assertEquals(
            ENGINE_MPV to EngineLadder.REASON_AUDIO_MPV,
            decide(audioUnplayable = true),
        )
    }

    @Test
    fun `the audio fallback sits before the forced engine but keeps the forced MPV reason`() {
        // 与运行期那条 tracks 回退同源：强制 ExoPlayer 也拦不住"这一场根本没声音"的救援；
        // 而用户本来就要 mpv 时，原因仍然是他自己的选择，不冒充能力兜底。
        assertEquals(
            ENGINE_MPV to EngineLadder.REASON_AUDIO_MPV,
            decide(audioUnplayable = true, forcedEngine = ENGINE_EXO),
        )
        assertEquals(
            ENGINE_MPV to EngineLadder.REASON_FORCED_MPV,
            decide(audioUnplayable = true, forcedEngine = ENGINE_MPV),
        )
    }

    @Test
    fun `the audio fallback still yields to a used-up mpv or a recorded picture failure`() {
        // mpv 这一场已经退回来过 / 本版本量化过"出不了画面"：宁可无声也要有画，提示交给界面。
        assertEquals(ENGINE_EXO to EngineLadder.REASON_DEFAULT_EXO, decide(audioUnplayable = true, mpvFallbackUsed = true))
        assertEquals(ENGINE_EXO to EngineLadder.REASON_DEFAULT_EXO, decide(audioUnplayable = true, mpvSupportedNow = false))
        // 版本戳不匹配（null）= 未知，允许这一轮重探：音频兜底照旧生效。
        assertEquals(ENGINE_MPV to EngineLadder.REASON_AUDIO_MPV, decide(audioUnplayable = true, mpvSupportedNow = null))
    }

    @Test
    fun `a muted decode strategy keeps the hardware video instead of entering mpv`() {
        // 4K/HDR + 音轨解不了 + mpv 硬件档确实失败过：这一场走 ExoPlayer 的硬件视频（静音），
        // 不进 mpv —— 进 mpv 只会得到 4K 软件解码，也就是"有声音、画面一直卡"的那个 bug。
        val muted = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = false)
        assertEquals(
            ENGINE_EXO to EngineLadder.REASON_AUDIO_MUTED,
            EngineLadder.decide(
                assRouted = false,
                audioUnplayable = true,
                forcedEngine = null,
                mpvFallbackUsed = false,
                mpvSupportedNow = null,
                supportStamp = "stamp1",
                audioStrategy = muted,
            ),
        )
    }

    @Test
    fun `a usable hardware tier still sends unplayable audio to mpv`() {
        // 同一份阶梯，硬件档可用时结论不变：mpv（硬件视频 + 软件音频）才是这一集该走的路。
        val usable = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = true)
        assertEquals(
            ENGINE_MPV to EngineLadder.REASON_AUDIO_MPV,
            EngineLadder.decide(
                assRouted = false,
                audioUnplayable = true,
                forcedEngine = null,
                mpvFallbackUsed = false,
                mpvSupportedNow = null,
                supportStamp = "stamp1",
                audioStrategy = usable,
            ),
        )
    }

    @Test
    fun `a muted strategy never overrides an explicit mpv choice`() {
        // 2 级是用户意图：静音只改变"能力兜底"那一支，不夺走用户显式选的引擎。
        val muted = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = false)
        assertEquals(
            ENGINE_MPV to EngineLadder.REASON_FORCED_MPV,
            EngineLadder.decide(
                assRouted = false,
                audioUnplayable = true,
                forcedEngine = ENGINE_MPV,
                mpvFallbackUsed = false,
                mpvSupportedNow = null,
                supportStamp = "stamp1",
                audioStrategy = muted,
            ),
        )
    }

    @Test
    fun `the audio fallback does not outrank the ASS route`() {
        // 顺序是需求：ASS 那一级有自己的原因文案，音频兜底不许把它盖成"音频无可用编码"。
        assertEquals(
            ENGINE_MPV to EngineLadder.REASON_ASS,
            decide(assRouted = true, audioUnplayable = true),
        )
    }

    @Test
    fun `the default engine is exoplayer`() {
        // 3 级：没选过引擎就是 ExoPlayer —— 实测首帧比 mpv 软解快约 2s。
        assertEquals(ENGINE_EXO to EngineLadder.REASON_DEFAULT_EXO, decide())
    }

    @Test
    fun `the default needs no mpv verdict to pick exoplayer`() {
        // 默认那一级根本不问 mpv 能力：不管探测结论是 false 还是"本场回退过"，结论都一样是 ExoPlayer，
        // 不能因为一条旧结论就把默认原因改写成 4 级的兜底文案。
        assertEquals(ENGINE_EXO to EngineLadder.REASON_DEFAULT_EXO, decide(mpvSupportedNow = false))
        assertEquals(ENGINE_EXO to EngineLadder.REASON_DEFAULT_EXO, decide(mpvSupportedNow = null))
        assertEquals(ENGINE_EXO to EngineLadder.REASON_DEFAULT_EXO, decide(mpvFallbackUsed = true))
    }

    @Test
    fun `an explicit MPV pref logs the pref instead of pretending it is the default`() {
        assertEquals(ENGINE_MPV to "enginePref=MPV（用户显式选择）", decide(forcedEngine = ENGINE_MPV))
    }

    @Test
    fun `a used-up fallback hands an explicit mpv pref to exoplayer`() {
        // 4 级只在用户要 mpv 时才有意义：既然这一场已经退回来过一次，就别再送进去。
        assertEquals(ENGINE_EXO to "fallbackUsed=true", decide(forcedEngine = ENGINE_MPV, mpvFallbackUsed = true))
    }

    @Test
    fun `a recorded mpv picture failure hands an explicit mpv pref to exoplayer`() {
        assertEquals(
            ENGINE_EXO to "mpvVideoSupported=false（版本戳=stamp1，内置 MPV 出不了画面）",
            decide(forcedEngine = ENGINE_MPV, mpvSupportedNow = false),
        )
    }

    @Test
    fun `an unknown mpv verdict does not pre-empt exoplayer on a forced pref`() {
        // 版本戳不匹配（null）= 本轮重探，但也只在 3 级之后才有意义：强制 ExoPlayer 仍然先按用户的选择走。
        assertEquals(ENGINE_EXO to "enginePref=EXOPLAYER（用户显式选择）", decide(forcedEngine = ENGINE_EXO, mpvSupportedNow = null))
    }

    @Test
    fun `a failed hardware tier never takes the engine away from an explicit mpv choice`() {
        // 引擎粘性（用户实测：选了 MPV，面板却写着 引擎=EXO）：硬件档不可用只把解码方式换成软件，
        // 引擎仍然是用户选的那个 mpv —— 4K 也一样（那是他选 mpv 的代价，不是换引擎的理由）。
        assertEquals(
            ENGINE_MPV to EngineStickiness.STAY_SOFTWARE_REASON,
            EngineLadder.decide(
                assRouted = false,
                audioUnplayable = false,
                forcedEngine = ENGINE_MPV,
                mpvFallbackUsed = false,
                mpvSupportedNow = null,
                supportStamp = "stamp1",
                mpvHardwareUsable = false,
                highLoadVideo = true,
            ),
        )
        // 音轨解不了 + 用户选了 mpv + 硬件档失败：同样留在 mpv（换引擎只会换来"没有声音"）。
        assertEquals(
            ENGINE_MPV to EngineStickiness.STAY_SOFTWARE_REASON,
            EngineLadder.decide(
                assRouted = false,
                audioUnplayable = true,
                forcedEngine = ENGINE_MPV,
                mpvFallbackUsed = false,
                mpvSupportedNow = null,
                supportStamp = "stamp1",
                mpvHardwareUsable = false,
                audioStrategy = DecodeStrategy.decide(highLoadVideo = true, audioPlayable = false, mpvHardwareUsable = false),
            ),
        )
    }

    @Test
    fun `a recorded picture failure still hands an explicit mpv pref to exoplayer`() {
        // 与"硬件档失败"分开：mpv 整条阶梯都没出过画面 = 完全无法播放，这时才允许兜底（面板的
        // 引擎来源 会写清原因，并要求一次界面提示）。
        assertEquals(
            ENGINE_EXO to "fallbackUsed=true",
            decide(forcedEngine = ENGINE_MPV, mpvFallbackUsed = true),
        )
    }

    @Test
    fun `the ASS route survives a used-up fallback so the retry can hand out libass`() {
        // 4 级写着"回退过就降级"，1 级却必须排在它前面：ASS 目标轨回退过一次仍然先按 ASS 走，
        // 具体给不给重试由 assGate 决定（本场一次）。顺序错了，一次瞬态的 Surface 超时就会把整场
        // ASS 变成 SsaParser 的基础样式。
        assertEquals(ENGINE_MPV to EngineLadder.REASON_ASS, decide(assRouted = true, mpvFallbackUsed = true))
    }

    @Test
    fun `the ASS gate is open while nothing went wrong`() {
        assertEquals(
            EngineLadder.AssGate(EngineLadder.ASS_REASON_FIRST, null),
            EngineLadder.assGate(mpvSupportedNow = true, fallbackUsed = false, assRetryUsed = false, supportStamp = "stamp1"),
        )
        // 本版本还没有可信结论（版本戳不匹配 -> null）也允许这一轮探测，不允许静默放弃。
        assertEquals(
            EngineLadder.AssGate(EngineLadder.ASS_REASON_FIRST, null),
            EngineLadder.assGate(mpvSupportedNow = null, fallbackUsed = false, assRetryUsed = false, supportStamp = "stamp1"),
        )
    }

    @Test
    fun `the ASS gate hands out exactly one retry after a fallback`() {
        // 回退过一次 + 重试还没用掉 -> 一次 ASS 重试（这就是"偶发一次 Surface 慢"仍然能拿回 libass 的路径）。
        assertEquals(
            EngineLadder.AssGate(EngineLadder.ASS_REASON_RETRY, null),
            EngineLadder.assGate(mpvSupportedNow = true, fallbackUsed = true, assRetryUsed = false, supportStamp = "stamp1"),
        )
        // 重试用掉之后才降级。
        assertEquals(
            EngineLadder.AssGate(null, "本场已回退过且 ASS 重试已用掉"),
            EngineLadder.assGate(mpvSupportedNow = true, fallbackUsed = true, assRetryUsed = true, supportStamp = "stamp1"),
        )
    }

    @Test
    fun `a recorded picture failure closes the ASS gate even with the retry unspent`() {
        // 真的确认过"出不了画面"就不再重试：那是设备能力结论，不是瞬态。
        assertEquals(
            EngineLadder.AssGate(null, "mpvVideoSupported=false（版本戳=stamp1，内置 MPV 出不了画面）"),
            EngineLadder.assGate(mpvSupportedNow = false, fallbackUsed = false, assRetryUsed = false, supportStamp = "stamp1"),
        )
        assertEquals(
            EngineLadder.AssGate(null, "mpvVideoSupported=false（版本戳=stamp1，内置 MPV 出不了画面）"),
            EngineLadder.assGate(mpvSupportedNow = false, fallbackUsed = true, assRetryUsed = false, supportStamp = "stamp1"),
        )
    }
}
