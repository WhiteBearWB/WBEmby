package com.whitebear.emby.core.net

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 装载重试的逐值契约：IO 族 5 次、退避 1/2/4/8/16s、第 6 次停手；非 IO 族**原样**走 media3 默认
 * （渐进式 (n-1)*1000 封顶 5000，4xx 直接不重试）。
 *
 * 这一组断言防的是两件事：
 *  1. 退避被改成"很短的重试"（那样重试 5 次也只是把同一份失败连问 5 遍）；
 *  2. 把 403/400/解析错误也卷进 5 次长退避（31 秒白等，而且 403 有自己的自愈）。
 *
 * 只断言纯函数与策略参数，不构造 LoadErrorInfo：那需要真实的 DataSpec/Uri（Android 类型），
 * 在 JVM 单测里没有意义 —— 判决逻辑全在 retryDelayMs 里，media3 适配层只是四行。
 */
class PlaybackLoadErrorPolicyTest {

    /** 默认策略的答案在本测试里是一个哨兵值：只关心"有没有被问到"，不关心具体数值。 */
    private val sentinel = 12_345L

    @Test
    fun ioBackoffIsOneTwoFourEightSixteenThenStop() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), PlaybackLoadRetry.ioDelaysMs())
        assertEquals(5, PlaybackLoadRetry.MAX_IO_RETRIES)
        assertEquals(16_000L, PlaybackLoadRetry.BACKOFF_CAP_MS)
        // 第 6 次失败之后不再重试（media3 的 TIME_UNSET 语义）。
        assertEquals(C.TIME_UNSET, PlaybackLoadRetry.ioDelayMs(6))
        assertEquals(C.TIME_UNSET, PlaybackLoadRetry.ioDelayMs(99))
        assertEquals(C.TIME_UNSET, PlaybackLoadRetry.ioDelayMs(0))
    }

    @Test
    fun ioErrorsAreRetriedFiveTimesWithThatBackoff() {
        val timeout = SocketTimeoutException("Read timed out")
        var fallbackCalls = 0
        val fallback = { fallbackCalls++; sentinel }

        assertEquals(1_000L, PlaybackLoadRetry.retryDelayMs(timeout, 1, fallback))
        assertEquals(2_000L, PlaybackLoadRetry.retryDelayMs(timeout, 2, fallback))
        assertEquals(4_000L, PlaybackLoadRetry.retryDelayMs(timeout, 3, fallback))
        assertEquals(8_000L, PlaybackLoadRetry.retryDelayMs(timeout, 4, fallback))
        assertEquals(16_000L, PlaybackLoadRetry.retryDelayMs(timeout, 5, fallback))
        assertEquals(C.TIME_UNSET, PlaybackLoadRetry.retryDelayMs(timeout, 6, fallback))
        assertEquals("IO 族一次都不该问默认策略", 0, fallbackCalls)
    }

    @Test
    fun everyInterruptionIoTypeGetsTheSameBackoff() {
        val family = listOf(
            SocketTimeoutException("Read timed out"),
            SocketException("Connection reset"),
            EOFException("unexpected end of stream"),
            UnknownHostException("media.example.com"),
            IOException("unexpected end of stream"),
        )
        for (error in family) {
            assertEquals(error.javaClass.simpleName, 4_000L, PlaybackLoadRetry.retryDelayMs(error, 3) { sentinel })
        }
    }

    @Test
    fun nonIoErrorsFallThroughToTheDefaultPolicyUntouched() {
        val forbidden = httpStatus(403)
        val malformed = ParserException.createForMalformedContainer("bad container", null)
        var fallbackCalls = 0
        val fallback = { fallbackCalls++; sentinel }

        // 4xx：默认策略说了算（它自己返回"不重试"），我们一个数都不改。
        assertEquals(sentinel, PlaybackLoadRetry.retryDelayMs(forbidden, 1, fallback))
        // 解析错误：同上（默认策略的 0/1/2/3/4/5000 渐进式）。
        assertEquals(sentinel, PlaybackLoadRetry.retryDelayMs(malformed, 3, fallback))
        assertEquals(2, fallbackCalls)
    }

    @Test
    fun loadableRetryCountIsRaisedFromTheMedia3DefaultOfThreeToFive() {
        // 旧值：media3 默认 3（不抬高的话第 4、5 次退避根本轮不到）。新值：5。
        assertEquals(3, DefaultLoadErrorHandlingPolicy().getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
        assertEquals(5, PlaybackLoadErrorPolicy().getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
        assertTrue(PlaybackLoadErrorPolicy().getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA) >= PlaybackLoadRetry.MAX_IO_RETRIES)
    }

    @Test
    fun onlyInterruptionIoCountsAsIo() {
        assertTrue(PlaybackLoadRetry.isIoInterruption(SocketTimeoutException("Read timed out")))
        assertTrue(PlaybackLoadRetry.isIoInterruption(SocketException("Connection reset")))
        assertTrue(PlaybackLoadRetry.isIoInterruption(EOFException("unexpected end of stream")))
        assertTrue(PlaybackLoadRetry.isIoInterruption(UnknownHostException("media.example.com")))
        assertTrue(PlaybackLoadRetry.isIoInterruption(IOException("unexpected end of stream")))

        assertFalse(PlaybackLoadRetry.isIoInterruption(null))
        assertFalse(
            "403 有自己的自愈，不许被当成链路中断重试 5 次",
            PlaybackLoadRetry.isIoInterruption(httpStatus(403)),
        )
        assertFalse(PlaybackLoadRetry.isIoInterruption(ParserException.createForMalformedContainer("bad", null)))
    }

    /**
     * 真实构造 HttpDataSource.InvalidResponseCodeException：它要求一个非空 DataSpec，而 DataSpec 又要求
     * 一个 Android 的 Uri（JVM 单测里只有会抛 "Stub!" 的桩）。这里用反射把 DataSpec 传成 null —— 判定只读
     * 类型，构造器也不碰这个字段，所以拿到的是一个可用于类型判定的真实实例。
     */
    private fun httpStatus(code: Int): HttpDataSource.InvalidResponseCodeException =
        HttpDataSource.InvalidResponseCodeException::class.java
            .getConstructor(
                Int::class.javaPrimitiveType,
                String::class.java,
                IOException::class.java,
                Map::class.java,
                DataSpec::class.java,
                ByteArray::class.java,
            )
            .newInstance(code, "Forbidden", null, emptyMap<String, List<String>>(), null, ByteArray(0))

    @Test
    fun bytesReadOfTheFailedLoadIsKeptAsEvidence() {
        val evidence = PlaybackLoadRetry.evidenceOf(7_340_032L, 1_073_741_824L, C.LENGTH_UNSET.toLong())

        assertEquals(7_340_032L, evidence.bytesRead)
        assertEquals("bytes=1073741824-", evidence.range)
    }

    @Test
    fun noDataSpecMeansUnknownRangeNotZero() {
        val evidence = PlaybackLoadRetry.evidenceOf(0L, null, null)

        assertEquals(0L, evidence.bytesRead)
        assertNull("没有 DataSpec 就没有 Range（上层写「未知」）", evidence.range)
    }

    @Test
    fun evidenceIsClearedByReset() {
        val policy = PlaybackLoadErrorPolicy()
        policy.reset()

        assertNull(policy.lastEvidence)
    }

    @Test
    fun rangeTextMatchesTheHeaderTheDataSourceSends() {
        // 开放区间（长度未知）：bytes=<起点>-
        assertEquals("bytes=1073741824-", PlaybackLoadRetry.rangeText(1_073_741_824L, C.LENGTH_UNSET.toLong()))
        // 定量区间：bytes=<起点>-<起点+长度-1>
        assertEquals("bytes=0-4194303", PlaybackLoadRetry.rangeText(0L, 4_194_304L))
    }
}
