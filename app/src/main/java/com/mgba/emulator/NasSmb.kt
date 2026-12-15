package com.mgba.emulator

import android.net.Uri
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbException
import jcifs.smb.SmbFile
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** NAS（SMB）上のファイル 1 件。DuoFileManager の RemoteFileItem の SMB 分と同じ項目 */
data class NasRemoteItem(
    val name: String,
    val isDirectory: Boolean,
    val size: Long,
    val modified: Long
)

/**
 * SMB 接続先 1 件分の設定。DuoFileManager の NetworkConnection のうち SMB が触る項目だけを持つ。
 * （port はプロファイル側の値で、実際の接続では [NasSmb] が標準ポートへ解決し直す。Duo と同じ）
 */
data class NasSmbConnection(
    val host: String,
    val port: Int = 445,
    val username: String = "",
    val domain: String = "",
    val name: String = "",
    val legacySmb1: Boolean = false
)

/**
 * SMB の接続レイヤー。DuoFileManager の NetworkRepository（LAN 機能）の接続部分を、そのままの
 * 順序・作法で移植したもの。ライブラリは Duo と同じ jcifs-ng 2.1.9。
 *
 * 接続の作法（Duo の vc1079 で確定した単一エンジン）：
 *  - 本人確認の順序：ユーザー名が明示されていれば USER のみ（ゲストへは落ちない）。
 *    空なら、成功したことのある組み合わせ（メモリ内だけの記録）→ 保存済みの接続情報 →
 *    ゲスト → 明示ゲスト（"guest"/空）→ 匿名、の順。
 *  - 方言の順序（プライベート LAN のみ）：SMB2/3 厳格 → SMB2/3 IPC 互換 → SMB2/3 緩和 →
 *    SMB1（445）→ SMB1 NetBIOS（139）。LAN の外では厳格のみ。
 *  - jcifs の呼び出しはタイムアウトで打ち切らない（遅くても成功した結果を捨てない。
 *    速さはソケットのタイムアウトと試行間の予算で縛る）。
 *  - 輸送・交渉の失敗はその方言を残りの本人確認でも使わない。認証の拒否はその本人確認を
 *    その方言の系統では使わない。
 *  - ゲスト系でサーバールートの共有が 0 件の結果は成功とみなさない。
 *  - 成功した組み合わせだけを覚え、失敗したら忘れて組み直す。
 *  - どの本人確認もサーバーに届いて拒否された場合の最終結果は「認証が必要」。
 *
 * Duo との唯一の違いは実行の土台だけで、Duo のコルーチンの代わりに mGBA の流儀
 * （裏の糸の上で同期的に呼ぶ。CloudSync と同じ）に置いてある。接続の手順・判定・
 * パラメータは Duo のまま変えていない。
 */
object NasSmb {

    /** SMB の互換モード（Duo の SmbCompatibilityMode と同じ） */
    enum class SmbCompatibilityMode {
        MODERN_SECURE,
        MODERN_IPC_COMPAT,
        MODERN_RELAXED,
        LEGACY_DIRECT,
        LEGACY_NETBIOS
    }

    /** 本人確認の種類（Duo の SmbCredentialMode と同じ） */
    enum class SmbCredentialMode { USER, GUEST, EXPLICIT_GUEST, ANONYMOUS }

    /** 最終結果：サーバーには届いたが、試した本人確認が全て拒否された（Duo の同名例外と同じ） */
    class SmbAuthenticationRequiredException(cause: Throwable?) : IOException("SMB authentication required", cause)

    /** ゲストのサーバールートで共有が 1 件も見えなかった（Duo の同名例外と同じ） */
    private class SmbGuestRootEmptyAuthException : IOException("SMB guest server root returned no visible shares")

    // ---- 接続先の解決（Duo の NetworkEndpointRules の SMB 分） ----

    private fun defaultPort(): Int = 445

    /**
     * ホスト欄の値を Duo の parseBareHost と同じ規則で確かめ、きれいなホスト名を返す。
     * スキーム付き（smb://）は受けず、ポートはホスト欄に書かせない。
     */
    fun resolveHost(hostValue: String): String {
        val raw = hostValue.trim()
        require(raw.isNotBlank() && !raw.contains("://")) { "Invalid SMB host" }
        val bracketed = raw.startsWith('[') || raw.endsWith(']')
        require(!bracketed || (raw.startsWith('[') && raw.endsWith(']'))) { "Invalid SMB host" }
        val cleanHost = stripIpv6Brackets(raw)
        require(cleanHost.isNotBlank()) { "Invalid SMB host" }
        validateHostCharacters(cleanHost)
        // ポートは別の欄で持つ。コロン 1 つの host:port 書きは IPv6 と間違えるので受けない
        require(cleanHost.count { it == ':' } != 1) { "Enter the SMB port in the port field" }
        return cleanHost
    }

    private fun stripIpv6Brackets(value: String): String =
        if (value.length >= 2 && value.first() == '[' && value.last() == ']') value.substring(1, value.length - 1) else value

    private fun validateHostCharacters(host: String) {
        require(host.none { ch ->
            ch == '/' || ch == '\\' || ch == '@' || ch == '?' || ch == '#' || ch == '[' || ch == ']' ||
                ch.isWhitespace() || Character.getType(ch) == Character.CONTROL.toInt() ||
                Character.getType(ch) == Character.FORMAT.toInt()
        }) { "Invalid network host" }
        if (':' in host) {
            require(runCatching { URI("http://[$host]/").host != null }.getOrDefault(false)) { "Invalid IPv6 host" }
        }
    }

    /** '$' で終わるサーバールートの共有は管理用・隠し共有（IPC$、C$ など。Duo の NetworkEndpointRules と同じ） */
    fun isHiddenSmbServerShareName(name: String): Boolean =
        name.trim().trimEnd('/').endsWith('$')

    // ---- jcifs の文脈（Duo の smbContext と同じ） ----

    private fun smbContext(
        c: NasSmbConnection,
        password: String,
        credentialMode: SmbCredentialMode,
        mode: SmbCompatibilityMode,
        probe: Boolean = false
    ): CIFSContext {
        val props = Properties().apply {
            when (mode) {
                SmbCompatibilityMode.MODERN_SECURE -> {
                    setProperty("jcifs.smb.client.minVersion", "SMB202")
                    setProperty("jcifs.smb.client.maxVersion", "SMB311")
                    setProperty("jcifs.smb.client.signingPreferred", "true")
                    setProperty("jcifs.smb.client.ipcSigningEnforced", "true")
                    setProperty("jcifs.smb.client.requireSecureNegotiate", "true")
                }
                SmbCompatibilityMode.MODERN_IPC_COMPAT -> {
                    setProperty("jcifs.smb.client.minVersion", "SMB202")
                    setProperty("jcifs.smb.client.maxVersion", "SMB311")
                    setProperty("jcifs.smb.client.signingPreferred", "true")
                    // jcifs-ng の既定は true。ゲストだけのアプライアンスは IPC$ の署名鍵を
                    // 持たずに共有だけ出せることがあるので、プライベート LAN でのみ緩めて試す
                    setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
                    setProperty("jcifs.smb.client.requireSecureNegotiate", "true")
                }
                SmbCompatibilityMode.MODERN_RELAXED -> {
                    setProperty("jcifs.smb.client.minVersion", "SMB202")
                    setProperty("jcifs.smb.client.maxVersion", "SMB311")
                    setProperty("jcifs.smb.client.signingPreferred", "true")
                    setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
                    setProperty("jcifs.smb.client.requireSecureNegotiate", "false")
                    setProperty("jcifs.smb.client.useSMB2Negotiation", "false")
                }
                SmbCompatibilityMode.LEGACY_DIRECT, SmbCompatibilityMode.LEGACY_NETBIOS -> {
                    setProperty("jcifs.smb.client.minVersion", "SMB1")
                    setProperty("jcifs.smb.client.maxVersion", "SMB1")
                    setProperty("jcifs.smb.client.signingPreferred", "false")
                    setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
                    setProperty("jcifs.smb.client.requireSecureNegotiate", "false")
                    setProperty("jcifs.smb.client.useSMB2Negotiation", "false")
                    setProperty("jcifs.smb.client.port139.enabled", "true")
                    setProperty("jcifs.resolveOrder", "BCAST,DNS")
                }
            }
            // jcifs-ng の既定は約 64 KiB。大きな連続転送が要求単位で律速になるので、
            // SMB2/3 では 1 MiB まで交渉できるようにする（SMB1 では内部で上限に丸められる）
            setProperty("jcifs.smb.client.rcv_buf_size", LAN_TRANSFER_BUFFER_BYTES.toString())
            setProperty("jcifs.smb.client.snd_buf_size", LAN_TRANSFER_BUFFER_BYTES.toString())
            if (probe) {
                // サーバールートの共有探し：応答しないゲストセッション（パスワード必須の
                // Windows PC など）で長く待たないよう、ソケット側で縛る
                setProperty("jcifs.smb.client.connTimeout", SMB_PROBE_CONNECT_TIMEOUT_MS.toString())
                setProperty("jcifs.smb.client.responseTimeout", SMB_PROBE_RESPONSE_TIMEOUT_MS.toString())
                setProperty("jcifs.smb.client.soTimeout", SMB_PROBE_SOCKET_TIMEOUT_MS.toString())
                setProperty("jcifs.smb.client.sessionTimeout", SMB_PROBE_SOCKET_TIMEOUT_MS.toString())
            } else {
                setProperty("jcifs.smb.client.connTimeout", "15000")
                setProperty("jcifs.smb.client.responseTimeout", "30000")
                setProperty("jcifs.smb.client.soTimeout", "35000")
                setProperty("jcifs.smb.client.sessionTimeout", "35000")
            }
        }
        val base = BaseContext(PropertyConfiguration(props))
        return when (credentialMode) {
            SmbCredentialMode.USER -> base.withCredentials(NtlmPasswordAuthenticator(c.domain, c.username, password))
            SmbCredentialMode.GUEST -> base.withGuestCrendentials()
            SmbCredentialMode.EXPLICIT_GUEST -> base.withCredentials(NtlmPasswordAuthenticator("", "guest", ""))
            SmbCredentialMode.ANONYMOUS -> base.withAnonymousCredentials()
        }
    }

    private fun <T> withSmbContext(
        c: NasSmbConnection,
        password: String,
        credentialMode: SmbCredentialMode,
        compatibilityMode: SmbCompatibilityMode,
        probe: Boolean = false,
        block: (CIFSContext) -> T
    ): T {
        val ctx = smbContext(c, password, credentialMode, compatibilityMode, probe)
        try {
            return block(ctx)
        } finally {
            runCatching { ctx.close() }
        }
    }

    // ---- 接続エンジン（Duo の withSmbAccess。vc1079 で確定した単一エンジン） ----

    /** 保存済みの接続情報の出所（NasSync が差す。成功した USER ログインのものだけが書かれる。Duo の savedSmbCredentialProvider と同じ） */
    @Volatile var savedCredentialProvider: ((String) -> NasSavedCredential?)? = null

    /** 保存済みの接続情報がサーバーに拒否されたときの知らせ（NasSync が差す。Duo の onSavedSmbCredentialRejected と同じ） */
    @Volatile var onSavedCredentialRejected: ((String) -> Unit)? = null

    /** 覚えた SMB の判断を全て忘れる（接続情報が変わったときなど。Duo の clearSmbSession と同じ） */
    fun clearSmbSession(host: String? = null) {
        if (host == null) smbSessionChoices.clear() else smbSessionChoices.remove(smbHostKey(host))
    }

    /**
     * SMB の閲覧・転送・テストは全てここを通る（Duo の withSmbAccess と同じ）。
     * [block] には、実際に使われている本人確認に合わせた接続先と文脈が渡る。
     */
    fun <T> withSmbAccess(
        c: NasSmbConnection,
        password: String,
        serverRootProbe: Boolean = false,
        block: (NasSmbConnection, CIFSContext) -> T
    ): T {
        val hostKey = smbHostKey(c.host)
        val explicitUser = c.username.isNotBlank()
        val modes = smbCompatibilityModes(c)

        // 1) 成功したことのある組み合わせを先に試す。その組み合わせからの本当のエラー
        // （ファイルが無いなど）はそのまま答えで、認証・輸送・方言の失敗だけ組み直す
        val cached = smbSessionChoices[hostKey]
        if (cached != null && cached.matches(c, password)) {
            val identity = cached.identity
            try {
                return runSmbAttempt(c, identity, cached.mode, serverRootProbe, block)
            } catch (t: Throwable) {
                // 入れ子のエンジン（SMB → SMB コピーの宛先など）が既に出した判断はそのまま
                if (t is SmbAuthenticationRequiredException) throw t
                if (!isSmbAuthenticationFailure(t) && !isSmbTransportFailure(t) && !isSmbCompatibilityFailure(t)) throw t
                smbSessionChoices.remove(hostKey)
            }
        }

        val identities = buildList {
            if (explicitUser) {
                add(SmbIdentity(SmbCredentialMode.USER, c.domain.trim(), c.username.trim(), password, saved = false))
            } else {
                savedSmbCredential(c.host)?.let { add(it) }
                add(SmbIdentity(SmbCredentialMode.GUEST))
                add(SmbIdentity(SmbCredentialMode.EXPLICIT_GUEST))
                add(SmbIdentity(SmbCredentialMode.ANONYMOUS))
            }
        }

        val started = System.nanoTime()
        val deadModes = mutableSetOf<SmbCompatibilityMode>()
        var authFailure: Throwable? = null
        var otherFailure: Throwable? = null
        var transportFailure: Throwable? = null
        var guestResponseTimeout = false

        identityLoop@ for (identity in identities) {
            val rejectedFamilies = mutableSetOf<Boolean>()
            for (mode in modes) {
                if (mode in deadModes) continue
                val legacyFamily = mode == SmbCompatibilityMode.LEGACY_DIRECT || mode == SmbCompatibilityMode.LEGACY_NETBIOS
                if (legacyFamily in rejectedFamilies) continue
                // サーバーが既に「駄目」と言ったあとは、ゲスト探しに何分もかけない
                if (identity.credential != SmbCredentialMode.USER && authFailure != null &&
                    elapsedMs(started) > SMB_GUEST_PROBE_BUDGET_WITH_AUTH_MS) break@identityLoop
                if (elapsedMs(started) > SMB_RESOLVE_HARD_BUDGET_MS) break@identityLoop
                try {
                    val result = runSmbAttempt(c, identity, mode, serverRootProbe, block)
                    smbSessionChoices[hostKey] = SmbSessionChoice(mode, identity, c.username.trim(), c.domain.trim(), password)
                    return result
                } catch (t: Throwable) {
                    if (t is SmbAuthenticationRequiredException) throw t
                    if (identity.credential != SmbCredentialMode.USER && isSmbResponseTimeout(t)) guestResponseTimeout = true
                    when {
                        isSmbAuthenticationFailure(t) -> {
                            authFailure = t
                            if (identity.saved && isSmbLogonRejected(t)) {
                                // 今は拒否される保存済み情報は繰り返し試さない（アカウントを
                                // ロックしないため）。忘れる
                                runCatching { onSavedCredentialRejected?.invoke(c.host) }
                            }
                            if (identity.credential == SmbCredentialMode.USER) {
                                // USER の拒否はその本人確認では確定。明示のユーザーは
                                // 入力し直し、保存済みならゲスト系へ進む
                                if (explicitUser) break@identityLoop else continue@identityLoop
                            }
                            // ゲストの空ルートはモード依存（nasne は SMB1 でだけ共有を出す）
                            if (t !is SmbGuestRootEmptyAuthException) rejectedFamilies += legacyFamily
                        }
                        isSmbTransportFailure(t) -> { transportFailure = t; deadModes += mode }
                        isSmbCompatibilityFailure(t) -> transportFailure = t
                        // 読み取り専用のサーバールート探しは、合わない方言から変なエラーが
                        // 返っても探し続ける。それ以外の操作（書き込み・削除）は繰り返さない
                        serverRootProbe -> otherFailure = t
                        else -> throw t
                    }
                }
            }
        }
        if (authFailure != null) throw SmbAuthenticationRequiredException(authFailure)
        // 接続はできたのにゲストのセッション・共有の要求へ全く答えないサーバー
        // （パスワード必須の Windows PC）は、タイムアウトではなく認証が必要という結果にする
        if (!explicitUser && serverRootProbe && guestResponseTimeout && otherFailure == null) {
            throw SmbAuthenticationRequiredException(transportFailure)
        }
        throw (otherFailure ?: transportFailure ?: IOException("SMB connection failed"))
    }

    private fun <T> runSmbAttempt(
        c: NasSmbConnection,
        identity: SmbIdentity,
        mode: SmbCompatibilityMode,
        serverRootProbe: Boolean,
        block: (NasSmbConnection, CIFSContext) -> T
    ): T {
        // block には実際に使われている本人確認が見えるので、ゲスト専用の規則
        // （空ルートなど）が保存済み USER に誤爆しない（逆も同じ）
        val target = smbConnectionForMode(c, mode).copy(
            username = if (identity.credential == SmbCredentialMode.USER) identity.username else "",
            domain = if (identity.credential == SmbCredentialMode.USER) identity.domain else ""
        )
        return withSmbContext(target, identity.password, identity.credential, mode, serverRootProbe) { ctx -> block(target, ctx) }
    }

    private data class SmbIdentity(
        val credential: SmbCredentialMode,
        val domain: String = "",
        val username: String = "",
        val password: String = "",
        val saved: Boolean = false
    )

    /** 成功したときだけ覚える、プロセス内だけの選択。保存はしない（Duo と同じ） */
    private data class SmbSessionChoice(
        val mode: SmbCompatibilityMode,
        val identity: SmbIdentity,
        val requestedUser: String,
        val requestedDomain: String,
        val requestedPassword: String
    ) {
        fun matches(c: NasSmbConnection, password: String): Boolean =
            if (c.username.isBlank()) requestedUser.isBlank()
            else requestedUser.equals(c.username.trim(), true) && requestedDomain.equals(c.domain.trim(), true) && requestedPassword == password
    }

    private val smbSessionChoices = ConcurrentHashMap<String, SmbSessionChoice>()

    private fun savedSmbCredential(host: String): SmbIdentity? {
        val saved = runCatching { savedCredentialProvider?.invoke(host) }.getOrNull() ?: return null
        if (saved.username.isBlank()) return null
        val raw = saved.username.trim()
        val separator = raw.indexOf('\\')
        val domain = if (separator > 0) raw.substring(0, separator) else ""
        val user = if (separator > 0) raw.substring(separator + 1) else raw
        if (user.isBlank()) return null
        return SmbIdentity(SmbCredentialMode.USER, domain, user, saved.password, saved = true)
    }

    private fun smbHostKey(host: String): String = host.trim().lowercase(Locale.ROOT)

    private fun elapsedMs(startNs: Long): Long = (System.nanoTime() - startNs) / 1_000_000L

    private fun smbCompatibilityModes(c: NasSmbConnection): List<SmbCompatibilityMode> {
        return if (isPrivateLanHost(c.host)) {
            listOf(
                SmbCompatibilityMode.MODERN_SECURE,
                SmbCompatibilityMode.MODERN_IPC_COMPAT,
                SmbCompatibilityMode.MODERN_RELAXED,
                SmbCompatibilityMode.LEGACY_DIRECT,
                SmbCompatibilityMode.LEGACY_NETBIOS
            )
        } else listOf(SmbCompatibilityMode.MODERN_SECURE)
    }

    private fun isPrivateLanHost(host: String): Boolean = runCatching {
        val address = InetAddress.getByName(host.trim().removePrefix("[").removeSuffix("]"))
        address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress
    }.getOrDefault(false)

    private fun smbConnectionForMode(c: NasSmbConnection, mode: SmbCompatibilityMode): NasSmbConnection {
        return when (mode) {
            SmbCompatibilityMode.LEGACY_DIRECT -> c.copy(port = 445, legacySmb1 = true)
            SmbCompatibilityMode.LEGACY_NETBIOS -> {
                val discoveredName = c.name.trim().takeIf(::isUsableNetbiosServerName)
                    ?: LanHostNameSupport.resolveDisplayName(c.host, 450)
                if (discoveredName != null) c.copy(host = discoveredName, port = 139, legacySmb1 = true)
                else c.copy(port = 139, legacySmb1 = true)
            }
            else -> c.copy(port = 445, legacySmb1 = false)
        }
    }

    private fun isUsableNetbiosServerName(value: String): Boolean {
        val name = value.trim()
        if (name.isBlank() || name.length > 15) return false
        if (name.matches(Regex("(?:\\d{1,3}\\.){3}\\d{1,3}"))) return false
        return name.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }

    // ---- パスと URL（Duo の smbFile / smbUrl と同じ） ----

    /**
     * サーバールートから要素ごとに解決する。jcifs-ng が相対名のエスケープを自分でやるので、
     * サーバーが返した名前（空白・%・#・非 ASCII を含む）を二重にエスケープしない。
     * （共有の一覧は取れるのに子フォルダや転送で失敗する、という壊れ方を避ける。Duo と同じ）
     */
    fun smbFile(c: NasSmbConnection, ctx: CIFSContext, path: String, directory: Boolean): SmbFile {
        val segments = path.trim().replace('\\', '/').trim('/').split('/').filter { it.isNotBlank() }
        require(segments.none { it == "." || it == ".." }) { "Invalid SMB path" }
        var current = SmbFile(smbUrl(c, "", directory = true), ctx)
        segments.forEachIndexed { index, segment ->
            val needsSlash = index < segments.lastIndex || directory
            current = SmbFile(current, segment + if (needsSlash) "/" else "")
        }
        return current
    }

    private fun smbUrl(c: NasSmbConnection, path: String, directory: Boolean): String {
        val rawPath = path.trim().trim('/').replace('\\', '/')
        val segments = rawPath.split('/').filter { it.isNotEmpty() }
        require(segments.none { it == "." || it == ".." }) { "Invalid SMB path" }
        val p = segments.joinToString("/") { Uri.encode(it) }
        // LAN 互換では内部で TCP/139 を選ぶことがある。ユーザーの設定は任意のポートを
        // 受けないので、許すのは標準の 2 つの輸送だけ（Duo と同じ）
        val requestedPort = if (c.port == 139) 139 else defaultPort()
        val cleanHost = resolveHost(c.host)
        require(requestedPort in 1..65535) { "Invalid network port" }
        val host = if (':' in cleanHost) "[$cleanHost]" else cleanHost
        val port = if (requestedPort != defaultPort()) ":$requestedPort" else ""
        val suffix = if (p.isBlank()) "" else p + if (directory) "/" else ""
        return "smb://$host$port/$suffix"
    }

    // ---- フォルダの一覧（Duo の listSmbDirectory と同じ） ----

    /** [remotePath] の中身を返す。失敗は例外（認証が必要なら [SmbAuthenticationRequiredException]） */
    fun listDirectory(c: NasSmbConnection, password: String, remotePath: String): List<NasRemoteItem> =
        withSmbAccess(c, password, serverRootProbe = remotePath.trim().trim('/').isBlank()) { target, ctx ->
            smbFile(target, ctx, remotePath, directory = true).use { root ->
                val serverRoot = remotePath.trim().trim('/').isBlank()
                val items = root.listFiles().filterNot { f ->
                    val n = runCatching { f.name.trimEnd('/') }.getOrDefault("")
                    n == "." || n == ".." || n.isBlank() ||
                        // サーバールートの '$' 終わりは管理用・IPC 共有。通常のフォルダではない
                        (serverRoot && isHiddenSmbServerShareName(n))
                }.map { f ->
                    f.use { file ->
                        NasRemoteItem(
                            name = file.name.trimEnd('/'),
                            isDirectory = file.isDirectory,
                            size = if (file.isDirectory) 0L else runCatching { file.length() }.getOrDefault(0L),
                            modified = runCatching { file.lastModified() }.getOrDefault(0L)
                        )
                    }
                }
                // ゲスト・匿名のサーバールートで共有が 0 件なのは、使える成功ではない。
                // サーバーの中には、今のゲスト本人確認では共有の列挙を隠すものがある。
                // 全ての方言とゲスト系を試し尽くし、それでも 0 件なら「認証が必要」と
                // して、保存済みの接続情報や入力へ進めるようにする。認証済み USER の
                // 閲覧は正当に空のことがあるので触らない（Duo と同じ）
                if (serverRoot && items.isEmpty() && target.username.isBlank() && isPrivateLanHost(c.host)) {
                    throw SmbGuestRootEmptyAuthException()
                }
                items
            }
        }

    // ---- フォルダの作成（フォルダ選び用。listDirectory と同じ接続の作法） ----

    /**
     * [remotePath] のフォルダを作る。既にあれば何もしない（何度呼んでも同じ結果）。
     * 親フォルダは存在している前提（選ばれたフォルダの直下に作る使い方だけを想定）。
     * 失敗は例外（認証が必要なら [SmbAuthenticationRequiredException]）
     */
    fun createDirectory(c: NasSmbConnection, password: String, remotePath: String) =
        withSmbAccess(c, password, serverRootProbe = false) { target, ctx ->
            smbFile(target, ctx, remotePath, directory = true).use { dir ->
                if (!dir.exists()) dir.mkdir()
            }
        }

    // ---- 失敗の分類（Duo の NetworkRepository の判定と同じ） ----

    /** ユーザー名・パスワードそのものが拒否された（このパスへの権限が無いだけ、ではない） */
    private fun isSmbLogonRejected(error: Throwable): Boolean {
        var current: Throwable? = error
        repeat(8) {
            val problem = current ?: return false
            if (problem is SmbAuthenticationRequiredException) return false
            if (problem is SmbException && problem.ntStatus in SMB_LOGON_REJECTED_STATUSES) return true
            current = problem.cause
        }
        return false
    }

    /** TCP はつながったが、SMB の応答が時間内に返らなかった */
    private fun isSmbResponseTimeout(error: Throwable): Boolean {
        var current: Throwable? = error
        repeat(10) {
            val problem = current ?: return false
            val message = problem.message.orEmpty().lowercase(Locale.ROOT)
            if (problem.javaClass.simpleName == "RequestTimeoutException" ||
                "waiting for response" in message || "read timed out" in message ||
                (problem is java.net.SocketTimeoutException && "connect" !in message)
            ) return true
            current = problem.cause
        }
        return false
    }

    /** 本人確認に依らない方言レベルの失敗（ポートが閉じている、SMB1 が切れている、など） */
    private fun isSmbTransportFailure(error: Throwable): Boolean {
        if (isSmbAuthenticationFailure(error)) return false
        var current: Throwable? = error
        repeat(10) {
            val problem = current ?: return false
            if (problem is java.net.ConnectException || problem is java.net.NoRouteToHostException ||
                problem is java.net.SocketTimeoutException || problem is java.net.UnknownHostException) return true
            val message = problem.message.orEmpty().lowercase(Locale.ROOT)
            if (listOf(
                    "failed to connect", "connection refused", "connection reset", "broken pipe",
                    "negotiat", "unsupported dialect", "not compatible", "timed out", "timeout",
                    "no route to host", "unknown host", "host unreachable"
                ).any(message::contains)
            ) return true
            current = problem.cause
        }
        return false
    }

    private fun isSmbCompatibilityFailure(error: Throwable): Boolean {
        if (isSmbAuthenticationFailure(error)) return false
        var current: Throwable? = error
        repeat(10) {
            val problem = current ?: return false
            val message = problem.message.orEmpty().lowercase(Locale.ROOT)
            if (listOf(
                    "ipc signing", "signing is enforced", "no signing is available", "signature",
                    "failed to connect", "not compatible", "negotiat", "secure negotiate",
                    "connection refused", "connection reset", "broken pipe", "transport",
                    "socket", "timed out", "timeout", "not supported", "unsupported dialect"
                ).any(message::contains)
            ) return true
            current = problem.cause
        }
        return false
    }

    private fun isSmbAuthenticationFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        repeat(8) {
            val problem = current ?: return false
            if (problem is SmbGuestRootEmptyAuthException) return true
            if (problem is SmbAuthenticationRequiredException) return true
            if (problem is SmbAuthException) return true
            if (problem is SmbException) {
                val status = problem.ntStatus
                if (status in SMB_AUTH_STATUSES) return true
            }
            current = problem.cause
        }
        return false
    }

    /** 同期側の表示振り分け用：この失敗は「認証」か（Duo の isSmbAuthenticationFailure と同じ判定） */
    fun isAuthFailure(error: Throwable): Boolean = isSmbAuthenticationFailure(error)

    /** 失敗の中にある SMB の NT ステータス（あれば。表示と記録用） */
    fun ntStatusOf(error: Throwable): Int? {
        var current: Throwable? = error
        repeat(8) {
            val problem = current ?: return null
            if (problem is SmbException) return problem.ntStatus
            current = problem.cause
        }
        return null
    }

    // ---- 定数（Duo と同じ値） ----

    /** 転送バッファ（Duo の LAN_TRANSFER_BUFFER_BYTES と同じ 1 MiB） */
    const val TRANSFER_BUFFER_BYTES = 1024 * 1024
    private const val LAN_TRANSFER_BUFFER_BYTES = TRANSFER_BUFFER_BYTES

    private const val SMB_PROBE_CONNECT_TIMEOUT_MS = 5_000
    private const val SMB_PROBE_RESPONSE_TIMEOUT_MS = 12_000
    private const val SMB_PROBE_SOCKET_TIMEOUT_MS = 15_000

    /** 本人確認が 1 つ拒否されたあと、ゲスト探しに使う上限 */
    private const val SMB_GUEST_PROBE_BUDGET_WITH_AUTH_MS = 20_000L

    /** 接続の組み直し全体の上限 */
    private const val SMB_RESOLVE_HARD_BUDGET_MS = 75_000L

    private val SMB_LOGON_REJECTED_STATUSES = setOf(
        0xC0000064.toInt(), // NO_SUCH_USER
        0xC000006A.toInt(), // WRONG_PASSWORD
        0xC000006D.toInt(), // LOGON_FAILURE
        0xC0000071.toInt(), // PASSWORD_EXPIRED
        0xC0000072.toInt(), // ACCOUNT_DISABLED
        0xC0000224.toInt(), // PASSWORD_MUST_CHANGE
        0xC0000234.toInt()  // ACCOUNT_LOCKED_OUT
    )

    private val SMB_AUTH_STATUSES = setOf(
        0xC0000022.toInt(), // ACCESS_DENIED
        0xC0000064.toInt(), // NO_SUCH_USER
        0xC000006A.toInt(), // WRONG_PASSWORD
        0xC000006D.toInt(), // LOGON_FAILURE
        0xC000006E.toInt(), // ACCOUNT_RESTRICTION
        0xC000006F.toInt(), // INVALID_LOGON_HOURS
        0xC0000070.toInt(), // INVALID_WORKSTATION
        0xC0000071.toInt(), // PASSWORD_EXPIRED
        0xC0000072.toInt(), // ACCOUNT_DISABLED
        0xC00000CA.toInt(), // NETWORK_ACCESS_DENIED
        0xC000015B.toInt(), // LOGON_TYPE_NOT_GRANTED
        0xC0000224.toInt(), // PASSWORD_MUST_CHANGE
        0xC0000234.toInt()  // ACCOUNT_LOCKED_OUT
    )
}
