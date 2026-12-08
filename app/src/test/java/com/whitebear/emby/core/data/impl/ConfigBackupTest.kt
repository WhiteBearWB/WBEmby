package com.whitebear.emby.core.data.impl

import com.whitebear.emby.core.data.PlaybackPrefs
import com.whitebear.emby.core.data.ProxyConfig
import com.whitebear.emby.core.data.SavedServer
import com.whitebear.emby.core.data.ServerLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D5 备份文件的契约：版本、缺字段、未知字段、口令。
 *
 * 这里只测 [BackupCodec] 与那三个纯函数 —— 文件读写在 [ConfigBackupFiles]（需要 Android Context）。
 */
class ConfigBackupTest {

    private val prefs = PlaybackPrefs(
        autoPlayNext = false,
        posterScale = "LARGE",
        preferredSubtitleLanguage = "eng",
        playerEngine = "MPV",
        playerEngineChosen = true,
        seekStepSeconds = 30,
        maxVideoBitrateMbps = 8,
        skipIntro = true,
        proxy = ProxyConfig(type = "HTTP", host = "10.0.0.2", port = 8080, username = "u", password = ""),
    )

    private val server = SavedServer(
        address = "http://192.168.1.12:8096",
        apiBase = "http://192.168.1.12:8096/emby",
        name = "白熊 Emby",
        version = "4.8.0.0",
        userName = "白熊",
        userId = "u1",
        token = null,
        lastUsedAt = 1_700_000_000_000L,
        password = "s3cret",
        lines = listOf(
            ServerLine(alias = "客厅", scheme = "http", host = "192.168.1.13", port = 8096, path = "emby"),
            ServerLine(alias = "仅直连", scheme = "https", host = "nas.example.com", port = 443, directOnly = true),
        ),
        activeLine = 1,
    )

    private fun encode(backup: ConfigBackup): String =
        BackupCodec.encode(backup, createdAt = 1_760_000_000_000L, appVersion = "1.0.0")

    private fun ok(text: String): ConfigBackup {
        val decoded = BackupCodec.decode(text)
        assertTrue("应当解码成功，实际是 $decoded", decoded is BackupDecode.Ok)
        return (decoded as BackupDecode.Ok).backup
    }

    private fun rejection(text: String): String = when (val decoded = BackupCodec.decode(text)) {
        is BackupDecode.Rejected -> decoded.reason
        is BackupDecode.Ok -> throw AssertionError("应当被拒绝，实际解码成功：$decoded")
    }

    // ------------------------------------------------------------------ 往返

    @Test
    fun aBackupSurvivesAFullRoundTrip() {
        val original = ConfigBackup(prefs = prefs, servers = listOf(server), includesPasswords = true)
        assertEquals(original, ok(encode(original)))
    }

    @Test
    fun theFileDeclaresItsFormatAndVersion() {
        val text = encode(ConfigBackup(prefs = prefs, servers = emptyList()))
        assertTrue(text.contains("\"format\": \"" + BACKUP_FORMAT + "\""))
        assertTrue(text.contains("\"version\": " + BACKUP_VERSION))
    }

    // ------------------------------------------------------------------ 版本

    @Test
    fun aNewerVersionIsRejected() {
        val text = encode(ConfigBackup(prefs = prefs)).replace("\"version\": 1", "\"version\": 2")
        val reason = rejection(text)
        assertTrue(reason, reason.contains("版本"))
    }

    @Test
    fun aFileWithoutAVersionIsRejected() {
        val reason = rejection("""{"format":"wbemby.backup","prefs":{}}""")
        assertTrue(reason, reason.contains("版本号"))
    }

    @Test
    fun somethingThatIsNotOurFileIsRejected() {
        assertTrue(rejection("not json at all").isNotBlank())
        assertTrue(rejection("[1,2,3]").isNotBlank())
        assertTrue(rejection("""{"format":"other.app","version":1}""").contains("WBEmby"))
    }

    // ------------------------------------------------------------------ 缺字段 / 未知字段

    @Test
    fun missingFieldsFallBackToTheDefaults() {
        val backup = ok("""{"version":1,"prefs":{"poster_scale":"XL"}}""")
        assertEquals("XL", backup.prefs.posterScale)
        assertEquals(PlaybackPrefs().autoPlayNext, backup.prefs.autoPlayNext)
        assertEquals(PlaybackPrefs().seekStepSeconds, backup.prefs.seekStepSeconds)
        assertEquals(PlaybackPrefs().proxy, backup.prefs.proxy)
        assertNull("没有服务器段 = 导入时不动服务器", backup.servers)
        assertEquals(PlaybackPrefs(), ok("""{"version":1}""").prefs)
    }

    @Test
    fun anEmptyServerListMeansNoServers() {
        assertEquals(emptyList<SavedServer>(), ok("""{"version":1,"servers":[]}""").servers)
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val text = """
            {"version":1,"format":"wbemby.backup","future":{"a":[1,2]},"prefs":{"poster_scale":"XS","nonsense":7},
             "servers":[{"apiBase":"http://h/emby","address":"http://h","unknown":true}]}
        """.trimIndent()
        val backup = ok(text)
        assertEquals("XS", backup.prefs.posterScale)
        assertEquals("http://h/emby", backup.servers?.single()?.apiBase)
    }

    @Test
    fun aBadlyTypedFieldFallsBackInsteadOfKillingTheImport() {
        // 手改过的文件把布尔写成字符串：那一项回默认，其余照读。
        val backup = ok("""{"version":1,"prefs":{"subtitles_enabled":"yes","poster_scale":"SMALL"}}""")
        assertEquals(PlaybackPrefs().subtitlesEnabled, backup.prefs.subtitlesEnabled)
        assertEquals("SMALL", backup.prefs.posterScale)
    }

    // ------------------------------------------------------------------ 口令

    @Test
    fun passwordsAreNotWrittenByDefault() {
        val text = encode(ConfigBackup(prefs = prefs, servers = listOf(server)))
        assertFalse("服务器口令不该出现在文件里", text.contains("s3cret"))
        assertFalse("口令键也不该出现", text.contains("password"))
        assertFalse("代理口令键不该出现", text.contains("proxy_pass"))
        assertFalse(text.contains("includesPasswords\": true"))

        val decoded = ok(text)
        assertNull(decoded.servers?.single()?.password)
        assertEquals("", decoded.prefs.proxy.password)
        assertFalse(decoded.includesPasswords)
    }

    @Test
    fun passwordsAreWrittenOnlyWhenExplicitlyAsked() {
        val text = encode(ConfigBackup(prefs = prefs, servers = listOf(server), includesPasswords = true))
        assertTrue(text.contains("s3cret"))
        assertTrue(ok(text).includesPasswords)
        assertEquals("s3cret", ok(text).servers?.single()?.password)
    }

    @Test
    fun theProxyPasswordFollowsTheSameSwitch() {
        val withSecret = prefs.copy(proxy = prefs.proxy.copy(password = "pxy"))
        assertFalse(encode(ConfigBackup(prefs = withSecret)).contains("pxy"))
        assertTrue(encode(ConfigBackup(prefs = withSecret, includesPasswords = true)).contains("pxy"))
    }

    @Test
    fun theLoginTokenIsNeverWrittenEvenWhenPasswordsAre() {
        val withToken = server.copy(token = "tok-abc")
        val text = encode(ConfigBackup(servers = listOf(withToken), includesPasswords = true))
        assertFalse("令牌是完整凭据，任何情况下都不进备份", text.contains("tok-abc"))
        assertNull(ok(text).servers?.single()?.token)
    }

    // ------------------------------------------------------------------ 逐项差异

    @Test
    fun theChangeListNamesWhatWillChange() {
        val changes = prefsChanges(PlaybackPrefs(), prefs)
        val labels = changes.map { it.label }
        assertTrue(labels.toString(), labels.contains("卡片尺寸"))
        assertTrue(labels.toString(), labels.contains("播放引擎"))
        val poster = changes.first { it.label == "卡片尺寸" }
        assertEquals("MEDIUM", poster.from)
        assertEquals("LARGE", poster.to)
        // 没变的项不该出现在确认页上
        assertFalse(labels.contains("自动续播"))
    }

    @Test
    fun theChangeListNeverPrintsAProxyPassword() {
        val before = PlaybackPrefs(proxy = ProxyConfig(type = "HTTP", host = "1.2.3.4", port = 8080, password = "old"))
        val after = before.copy(proxy = before.proxy.copy(password = "brand-new"))
        val change = prefsChanges(before, after).single { it.label == "代理口令" }
        assertEquals("已设置", change.from)
        assertEquals("已设置", change.to)
    }

    @Test
    fun serverChangesReportAddsRemovalsAndUpdates() {
        val other = server.copy(apiBase = "http://other/emby", name = "另一台", password = null)
        val changed = server.copy(password = null)
        val changes = serverChanges(listOf(server), listOf(changed, other))
        val labels = changes.map { it.label }
        assertTrue(labels.toString(), labels.any { it.startsWith("更新服务器") })
        assertTrue(labels.toString(), labels.contains("新增服务器 · 另一台"))
        assertEquals(2, changes.size)

        assertEquals(listOf("移除服务器 · 白熊 Emby"), serverChanges(listOf(server), emptyList()).map { it.label })
    }

    // ------------------------------------------------------------------ 覆盖时的保留规则

    @Test
    fun importingKeepsTheServerYouAreLoggedInTo() {
        val imported = listOf(server.copy(apiBase = "http://other/emby", lastUsedAt = 5L))
        val merged = mergeImportedServers(imported, listOf(server), sessionApiBase = server.apiBase + "/")
        assertTrue(merged.map { it.apiBase }.toString(), merged.any { it.apiBase == server.apiBase })
        assertEquals(2, merged.size)
    }

    @Test
    fun importingDoesNotDuplicateTheServerAlreadyInTheFile() {
        val merged = mergeImportedServers(listOf(server), listOf(server), sessionApiBase = server.apiBase)
        assertEquals(1, merged.size)
    }

    @Test
    fun importingDoesNotResurrectAnythingWhenNothingIsLoggedIn() {
        val imported = listOf(server.copy(apiBase = "http://other/emby"))
        assertEquals(1, mergeImportedServers(imported, listOf(server), sessionApiBase = null).size)
    }
}
