package jp.demo.mistlocation

import android.app.Activity
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.microsoft.identity.client.AcquireTokenParameters
import com.microsoft.identity.client.AcquireTokenSilentParameters
import com.microsoft.identity.client.AuthenticationCallback
import com.microsoft.identity.client.IAccount
import com.microsoft.identity.client.IAuthenticationResult
import com.microsoft.identity.client.IPublicClientApplication
import com.microsoft.identity.client.ISingleAccountPublicClientApplication
import com.microsoft.identity.client.PublicClientApplication
import com.microsoft.identity.client.SignInParameters
import com.microsoft.identity.client.SilentAuthenticationCallback
import com.microsoft.identity.client.exception.MsalException
import com.microsoft.identity.client.exception.MsalUiRequiredException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Microsoft 365（Teams / Outlook）の予定を読む。
 *
 *  - MSAL でサインイン（委任アクセス許可 User.Read / Calendars.Read のみ。アプリにシークレットは持たない）
 *  - Microsoft Graph の /me/calendarView で今日の会議を取得
 *  - 会議の「場所」（会議室リソース or 自由入力）と Mist のゾーン名を突き合わせる
 *  - 会議の本文に貼られたリンク（Teams の参加リンク以外）を「資料」として扱う
 *  - 会議室の予約状況（空予約の検知用）を /me/calendar/getSchedule で取得
 *  - 現在地を Teams のステータスメッセージに書く（Presence.ReadWrite）
 *
 * 接続先（クライアント ID・テナント ID・署名ハッシュ・サーバー URL）は config.properties（または環境変数）→ BuildConfig（どれも秘密ではない）。
 */
class TeamsCalendar(private val activity: Activity, private val listener: Listener) {

    interface Listener {
        /** 起動時、前回のサインインが残っているかどうかが分かったとき */
        fun onTeamsReady(signedIn: Boolean)
        fun onTeamsSignedIn(userName: String)
        fun onTeamsSignedOut()
        fun onTeamsMeetingsUpdated(meetings: List<Meeting>)
        fun onTeamsError(message: String)
    }

    data class Meeting(
        val id: String,
        val subject: String,
        val start: Long,
        val end: Long,
        val rooms: List<String>,
        val materialUrls: List<String>,
        val joinUrl: String?,
        val participants: List<String>,
        /** 参加者の名前 → メールアドレス（未着の人に Teams で連絡するときに使う） */
        val participantEmails: Map<String, String> = emptyMap(),
    ) {
        fun isAroundNow(now: Long = System.currentTimeMillis()) =
            now in (start - EARLY_ENTRY_MS)..end

        /**
         * この会議がそのゾーン（会議室）で行われるか。
         * 会議室を「出席者」として招待した場合、Teams によっては種別が resource にならないので、
         * 出席者の名前がゾーン名と同じ場合も会議室とみなす。
         */
        fun isHeldIn(zoneName: String) =
            rooms.any { sameName(it, zoneName) } || participants.any { sameName(it, zoneName) }

        /** 会議室を除いた、人の参加者 */
        fun peopleExcept(room: String) = participants.filterNot { sameName(it, room) || it in rooms }
    }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var app: ISingleAccountPublicClientApplication? = null
    private var account: IAccount? = null

    val isSignedIn: Boolean get() = account != null

    /** MSAL を初期化し、前回サインインしていれば予定を読み込む。 */
    fun init() {
        if (!isConfigured) return
        val config = File(activity.filesDir, "msal_config.json").apply { writeText(configJson()) }
        PublicClientApplication.createSingleAccountPublicClientApplication(
            activity.applicationContext, config,
            object : IPublicClientApplication.ISingleAccountApplicationCreatedListener {
                override fun onCreated(application: ISingleAccountPublicClientApplication) {
                    app = application
                    sharedApp = application
                    loadCurrentAccount()
                }

                override fun onError(exception: MsalException) {
                    Log.w(TAG, "MSAL init failed", exception)
                    listener.onTeamsError("Microsoft サインインの準備に失敗しました（${exception.errorCode}）")
                }
            })
    }

    private fun loadCurrentAccount() {
        val a = app ?: return
        a.getCurrentAccountAsync(object : ISingleAccountPublicClientApplication.CurrentAccountCallback {
            override fun onAccountLoaded(activeAccount: IAccount?) {
                account = activeAccount
                sharedAccount = activeAccount
                listener.onTeamsReady(activeAccount != null)
                if (activeAccount != null) refresh()
            }

            override fun onAccountChanged(priorAccount: IAccount?, currentAccount: IAccount?) {
                account = currentAccount
                sharedAccount = currentAccount
                if (currentAccount == null) {
                    latest = emptyList()
                    listener.onTeamsSignedOut()
                }
            }

            override fun onError(exception: MsalException) {
                Log.w(TAG, "getCurrentAccount failed", exception)
                listener.onTeamsReady(false)
            }
        })
    }

    fun signIn() {
        val a = app ?: run { listener.onTeamsError("Microsoft サインインの準備ができていません"); return }
        a.signIn(
            SignInParameters.builder()
                .withActivity(activity)
                .withScopes(SIGN_IN_SCOPES)
                .withCallback(object : AuthenticationCallback {
                    override fun onSuccess(result: IAuthenticationResult) {
                        account = result.account
                        sharedAccount = result.account
                        fetch(result.accessToken, announceUser = true)
                    }

                    override fun onError(exception: MsalException) {
                        Log.w(TAG, "signIn failed", exception)
                        listener.onTeamsError("サインインできませんでした（${exception.errorCode}）")
                    }

                    override fun onCancel() {}
                })
                .build()
        )
    }

    fun signOut() {
        val a = app ?: return
        a.signOut(object : ISingleAccountPublicClientApplication.SignOutCallback {
            override fun onSignOut() {
                account = null
                sharedAccount = null
                latest = emptyList()
                listener.onTeamsSignedOut()
            }

            override fun onError(exception: MsalException) {
                listener.onTeamsError("サインアウトに失敗しました（${exception.errorCode}）")
            }
        })
    }

    /** 今日の予定を取り直す（サインイン済みのときだけ）。 */
    fun refresh() {
        val a = app ?: return
        val acc = account ?: return
        a.acquireTokenSilentAsync(
            AcquireTokenSilentParameters.Builder()
                .forAccount(acc)
                .fromAuthority(authority())
                .withScopes(SCOPES)
                .withCallback(object : SilentAuthenticationCallback {
                    override fun onSuccess(result: IAuthenticationResult) = fetch(result.accessToken, announceUser = false)
                    override fun onError(exception: MsalException) {
                        if (exception is MsalUiRequiredException) {
                            listener.onTeamsError("Microsoft のサインインが切れました。設定からサインインし直してください。")
                        } else {
                            Log.w(TAG, "silent token failed", exception)
                        }
                    }
                })
                .build()
        )
    }

    fun shutdown() = io.shutdownNow()

    // ---------------------------------------------------------------- Graph

    private fun fetch(token: String, announceUser: Boolean) {
        io.execute {
            try {
                if (announceUser) {
                    val me = JSONObject(graphGet("/v1.0/me?\$select=displayName", token))
                    val name = me.optString("displayName")
                    main.post { listener.onTeamsSignedIn(name) }
                }
                val meetings = loadToday(token)
                val rooms = loadRooms(token)
                val bookings = rooms?.let { loadRoomBookings(token, it) }
                main.post {
                    latest = meetings
                    if (rooms != null) knownRooms = rooms.map { it.first }
                    if (bookings != null) roomBookings = bookings
                    listener.onTeamsMeetingsUpdated(meetings)
                }
            } catch (e: Exception) {
                Log.w(TAG, "graph failed", e)
                main.post { listener.onTeamsError("予定を読み込めませんでした（${e.message ?: e.javaClass.simpleName}）") }
            }
        }
    }

    private fun loadToday(token: String): List<Meeting> {
        val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
        val cal = Calendar.getInstance(tokyo).apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = tokyo }
        val from = iso.format(cal.time)
        cal.add(Calendar.DAY_OF_MONTH, 1)
        val to = iso.format(cal.time)

        val path = "/v1.0/me/calendarView" +
            "?startDateTime=${enc(from)}&endDateTime=${enc(to)}" +
            "&\$select=id,subject,start,end,location,locations,attendees,organizer,body,onlineMeeting,isCancelled" +
            "&\$orderby=start/dateTime&\$top=50"
        val values = JSONObject(graphGet(path, token)).optJSONArray("value") ?: JSONArray()
        return (0 until values.length()).map { values.getJSONObject(it) }
            .filterNot { it.optBoolean("isCancelled") }
            .map { parseMeeting(it) }
    }

    /**
     * Exchange に登録された会議室（Room メールボックス）の名前一覧。
     * Place.Read.All の同意がない・まだ同期されていない場合は null（呼び出し側は今日の会議に出てきた会議室で補う）。
     */
    private fun loadRooms(token: String): List<Pair<String, String>>? = try {
        val values = JSONObject(graphGet("/v1.0/places/microsoft.graph.room?\$select=displayName,emailAddress&\$top=200", token))
            .optJSONArray("value") ?: JSONArray()
        (0 until values.length()).map { values.getJSONObject(it) }
            .map { it.optString("displayName") to it.optString("emailAddress") }
            .filter { it.first.isNotBlank() }
    } catch (e: Exception) {
        Log.w(TAG, "rooms not available: ${e.message}")
        null
    }

    /**
     * 会議室ごとの今日の予約（空き時間情報）。自分が招待されていない会議も、時間帯だけは分かる。
     * 取れなければ null。
     */
    private fun loadRoomBookings(token: String, rooms: List<Pair<String, String>>): Map<String, List<Booking>>? = try {
        val withMail = rooms.filter { it.second.contains('@') }
        val byMail = withMail.associate { it.second.lowercase(Locale.ROOT) to it.first }
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val from = iso.format(cal.time)
        cal.add(Calendar.DAY_OF_MONTH, 1)
        val to = iso.format(cal.time)
        val result = HashMap<String, List<Booking>>()
        withMail.chunked(20).forEach { chunk ->
            val body = JSONObject()
                .put("schedules", JSONArray(chunk.map { it.second }))
                .put("startTime", JSONObject().put("dateTime", from).put("timeZone", "UTC"))
                .put("endTime", JSONObject().put("dateTime", to).put("timeZone", "UTC"))
                .put("availabilityViewInterval", 15)
            val values = JSONObject(graphPost("/v1.0/me/calendar/getSchedule", token, body.toString()))
                .optJSONArray("value") ?: JSONArray()
            for (i in 0 until values.length()) {
                val v = values.getJSONObject(i)
                val room = byMail[v.optString("scheduleId").lowercase(Locale.ROOT)] ?: continue
                val items = v.optJSONArray("scheduleItems") ?: JSONArray()
                result[room] = (0 until items.length()).map { items.getJSONObject(it) }
                    .filter { it.optString("status") != "free" }
                    .map { Booking(parseUtc(it.optJSONObject("start")), parseUtc(it.optJSONObject("end")), it.optString("subject").ifBlank { null }) }
            }
        }
        result
    } catch (e: Exception) {
        Log.w(TAG, "room schedules not available: ${e.message}")
        null
    }

    /**
     * Teams のステータスメッセージを書き換える（例：「会議室A にいます」）。2 時間で自動的に消える。
     * Presence.ReadWrite の同意がまだなければ、一度だけサインイン画面で同意をもらう。
     */
    fun setStatusMessage(text: String, callback: (Boolean, String?) -> Unit) {
        val a = app ?: run { callback(false, "サインインしていません"); return }
        val acc = account ?: run { callback(false, "サインインしていません"); return }
        val send = { token: String ->
            io.execute {
                try {
                    val expiry = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                        .apply { timeZone = TimeZone.getTimeZone("UTC") }
                        .format(java.util.Date(System.currentTimeMillis() + 2 * 60 * 60 * 1000L))
                    val body = JSONObject().put(
                        "statusMessage", JSONObject()
                            .put("message", JSONObject().put("content", text).put("contentType", "text"))
                            .put("expiryDateTime", JSONObject().put("dateTime", expiry).put("timeZone", "UTC")),
                    )
                    graphPost("/v1.0/me/presence/setStatusMessage", token, body.toString())
                    main.post { callback(true, null) }
                } catch (e: Exception) {
                    Log.w(TAG, "setStatusMessage failed", e)
                    main.post { callback(false, "Teams のステータスを更新できませんでした（${e.message}）") }
                }
            }
        }
        a.acquireTokenSilentAsync(
            AcquireTokenSilentParameters.Builder()
                .forAccount(acc)
                .fromAuthority(authority())
                .withScopes(PRESENCE_SCOPES)
                .withCallback(object : SilentAuthenticationCallback {
                    override fun onSuccess(result: IAuthenticationResult) = send(result.accessToken)
                    override fun onError(exception: MsalException) {
                        if (exception is MsalUiRequiredException && !presencePrompted) {
                            presencePrompted = true
                            a.acquireToken(
                                AcquireTokenParameters.Builder()
                                    .startAuthorizationFromActivity(activity)
                                    .forAccount(acc)
                                    .withScopes(PRESENCE_SCOPES)
                                    .withCallback(object : AuthenticationCallback {
                                        override fun onSuccess(result: IAuthenticationResult) = send(result.accessToken)
                                        override fun onError(exception: MsalException) {
                                            main.post { callback(false, "Teams のステータス更新が許可されていません（${exception.errorCode}）") }
                                        }

                                        override fun onCancel() {
                                            main.post { callback(false, null) }
                                        }
                                    })
                                    .build()
                            )
                        } else {
                            main.post { callback(false, null) }
                        }
                    }
                })
                .build()
        )
    }

    private var presencePrompted = false

    private fun parseMeeting(o: JSONObject): Meeting {
        val rooms = LinkedHashSet<String>()
        o.optJSONArray("locations")?.let { arr ->
            for (i in 0 until arr.length()) arr.getJSONObject(i).optString("displayName").takeIf { it.isNotBlank() }?.let(rooms::add)
        }
        o.optJSONObject("location")?.optString("displayName")?.takeIf { it.isNotBlank() }?.let { s ->
            // 「会議室A; 会議室B」のように複数入ることがある
            s.split(';', '；').map { it.trim() }.filter { it.isNotEmpty() }.forEach(rooms::add)
        }

        val people = LinkedHashSet<String>()
        val emails = HashMap<String, String>()
        o.optJSONObject("organizer")?.optJSONObject("emailAddress")?.let { e ->
            val name = e.optString("name")
            if (name.isNotBlank()) {
                people.add(name)
                e.optString("address").takeIf { it.contains('@') }?.let { emails[name] = it }
            }
        }
        o.optJSONArray("attendees")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.getJSONObject(i)
                val name = a.optJSONObject("emailAddress")?.optString("name").orEmpty()
                if (name.isBlank()) continue
                if (a.optString("type") == "resource") {
                    rooms.add(name)
                } else {
                    people.add(name)
                    a.optJSONObject("emailAddress")?.optString("address")?.takeIf { it.contains('@') }?.let { emails[name] = it }
                }
            }
        }

        val html = o.optJSONObject("body")?.optString("content").orEmpty()
        val joinUrl = o.optJSONObject("onlineMeeting")?.optString("joinUrl")?.takeIf { it.isNotBlank() }

        return Meeting(
            id = o.optString("id"),
            subject = o.optString("subject").ifBlank { "（件名なし）" },
            start = parseUtc(o.optJSONObject("start")),
            end = parseUtc(o.optJSONObject("end")),
            rooms = rooms.toList(),
            materialUrls = extractMaterialLinks(html),
            joinUrl = joinUrl,
            participants = people.toList(),
            participantEmails = emails,
        )
    }

    private fun graphGet(path: String, token: String): String {
        val conn = URI("https://graph.microsoft.com$path").toURL().openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Prefer", "outlook.timezone=\"UTC\"")
            val code = conn.responseCode
            if (code != 200) throw IllegalStateException("Graph $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun graphPost(path: String, token: String, json: String): String {
        val conn = URI("https://graph.microsoft.com$path").toURL().openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Prefer", "outlook.timezone=\"UTC\"")
            conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Graph $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // ---------------------------------------------------------------- 設定

    private fun authority() = "https://login.microsoftonline.com/${BuildConfig.MS_TENANT_ID}"

    private fun configJson(): String {
        val redirect = "msauth://${activity.packageName}/${enc(BuildConfig.MS_SIGNATURE_HASH)}"
        return JSONObject()
            .put("client_id", BuildConfig.MS_CLIENT_ID)
            .put("redirect_uri", redirect)
            .put("authorization_user_agent", "DEFAULT")
            .put("account_mode", "SINGLE")
            .put("broker_redirect_uri_registered", false)
            .put("authorities", JSONArray().put(
                JSONObject().put("type", "AAD").put("default", true)
                    .put("audience", JSONObject().put("type", "AzureADMyOrg").put("tenant_id", BuildConfig.MS_TENANT_ID))
            ))
            .toString()
    }

    companion object {
        private const val TAG = "TeamsCalendar"
        /** 予定の取得に使う権限 */
        private val SCOPES = listOf("User.Read", "Calendars.Read")
        /** Teams のステータスメッセージの書き換えに使う権限 */
        private val PRESENCE_SCOPES = listOf("Presence.ReadWrite")
        /** サインイン時に同意をもらう権限（会議室一覧の取得に Place.Read.All、ステータス更新に Presence.ReadWrite を追加） */
        private val SIGN_IN_SCOPES = SCOPES + "Place.Read.All" + PRESENCE_SCOPES
        /** 会議開始の何分前から「この会議の部屋に入った」とみなすか */
        private const val EARLY_ENTRY_MS = 15 * 60 * 1000L

        /** 最後に読み込んだ今日の会議（利用状況画面からも参照する） */
        @Volatile
        var latest: List<Meeting> = emptyList()
            private set

        val isConfigured: Boolean
            get() = BuildConfig.MS_CLIENT_ID.isNotBlank() &&
                BuildConfig.MS_TENANT_ID.isNotBlank() &&
                BuildConfig.MS_SIGNATURE_HASH.isNotBlank() &&
                BuildConfig.API_BASE_URL.isNotBlank()

        /** 中継サーバー（Azure Functions）を呼ぶための権限 */
        private val API_SCOPES get() = listOf("api://${BuildConfig.MS_CLIENT_ID}/access_as_user")

        @Volatile private var sharedApp: ISingleAccountPublicClientApplication? = null
        @Volatile private var sharedAccount: IAccount? = null

        /**
         * 中継サーバー用のアクセストークンを取る。
         * まず画面を出さずに取り、同意が必要なときだけ（activity を渡していれば）サインイン画面を出す。
         * 結果はメインスレッドで callback(token, エラーメッセージ) に返す。
         */
        fun apiToken(activity: Activity?, callback: (String?, String?) -> Unit) {
            val main = Handler(Looper.getMainLooper())
            val a = sharedApp
            val acc = sharedAccount
            if (a == null || acc == null) { main.post { callback(null, "サインインしていません") }; return }
            val interactive = object : AuthenticationCallback {
                override fun onSuccess(result: IAuthenticationResult) { main.post { callback(result.accessToken, null) } }
                override fun onError(exception: MsalException) { main.post { callback(null, "サーバーへの接続を許可できませんでした（${exception.errorCode}）") } }
                override fun onCancel() { main.post { callback(null, "キャンセルされました") } }
            }
            a.acquireTokenSilentAsync(
                AcquireTokenSilentParameters.Builder()
                    .forAccount(acc)
                    .fromAuthority("https://login.microsoftonline.com/${BuildConfig.MS_TENANT_ID}")
                    .withScopes(API_SCOPES)
                    .withCallback(object : SilentAuthenticationCallback {
                        override fun onSuccess(result: IAuthenticationResult) { main.post { callback(result.accessToken, null) } }
                        override fun onError(exception: MsalException) {
                            if (exception is MsalUiRequiredException && activity != null) {
                                a.acquireToken(
                                    AcquireTokenParameters.Builder()
                                        .startAuthorizationFromActivity(activity)
                                        .forAccount(acc)
                                        .withScopes(API_SCOPES)
                                        .withCallback(interactive)
                                        .build()
                                )
                            } else {
                                main.post { callback(null, "サーバー用のトークンを取得できませんでした（${exception.errorCode}）") }
                            }
                        }
                    })
                    .build()
            )
        }

        /** 会議室ごとの今日の予約（Graph getSchedule から取得） */
        @Volatile
        var roomBookings: Map<String, List<Booking>> = emptyMap()
            private set

        /** いまの時刻にかかっている、その会議室の予約 */
        fun bookingNow(room: String, now: Long = System.currentTimeMillis()): Booking? =
            roomBookings.entries.firstOrNull { sameName(it.key, room) }?.value
                ?.firstOrNull { now >= it.start - 5 * 60 * 1000L && now < it.end }

        /** Exchange の会議室一覧（Graph /places から取得） */
        @Volatile
        var knownRooms: List<String> = emptyList()
            private set

        /**
         * Mist のゾーンが会議室かどうか：Exchange の会議室、または今日の会議の場所と同じ名前なら会議室。
         * Teams 未連携のときは null（呼び出し側でキーワード判定にする）。
         */
        fun isMeetingRoom(zoneName: String): Boolean? {
            val names = knownRooms + latest.flatMap { it.rooms }
            if (names.isEmpty()) return null
            return names.any { sameName(it, zoneName) }
        }

        /** 今この部屋（ゾーン）で行われている会議 */
        fun meetingInRoom(zoneName: String, now: Long = System.currentTimeMillis()): Meeting? =
            latest.firstOrNull { it.isAroundNow(now) && it.isHeldIn(zoneName) }

        /**
         * Exchange の会議室名と Mist のゾーン名が同じかどうか。
         * 空白・アンダースコア・全角半角・大文字小文字の違いだけは無視する
         * （「Conference_Room_A」「Conference Room A」「conference room a」は同じ扱い）。
         */
        fun sameName(a: String, b: String): Boolean {
            fun norm(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
                .replace(Regex("[\\s_\\-]+"), "").lowercase(Locale.ROOT)
            val x = norm(a)
            return x.isNotEmpty() && x == norm(b)
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        internal fun parseUtc(o: JSONObject?): Long {
            val s = o?.optString("dateTime").orEmpty().take(19)
            if (s.isEmpty()) return 0
            return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(s)?.time ?: 0
        }

        private val IGNORED_HOSTS = listOf(
            "teams.microsoft.com", "teams.live.com", "aka.ms", "go.microsoft.com",
            "support.microsoft.com", "www.microsoft.com", "microsoft.com",
        )

        /** 会議本文の HTML から「資料」らしいリンクを取り出す（Teams 参加リンクやヘルプは除く） */
        fun extractMaterialLinks(html: String): List<String> {
            val found = LinkedHashSet<String>()
            // ① リンクになっている URL（<a href="...">）
            val linked = Regex("href=\"(https?://[^\"]+)\"", RegexOption.IGNORE_CASE).findAll(html).map { it.groupValues[1] }
            // ② リンクになっていない、文字で貼られただけの URL（タグを除いた本文から探す）
            val text = html.replace(Regex("<[^>]+>"), " ")
            val plain = Regex("https?://[^\\s\"'<>　、。）)]+").findAll(text).map { it.value }
            (linked + plain).forEach { raw ->
                var url = raw.replace("&amp;", "&")
                // Defender の安全なリンクで包まれていたら中身を取り出す
                if (url.contains("safelinks.protection.outlook.com")) {
                    Uri.parse(url).getQueryParameter("url")?.let { url = it }
                }
                // 取り出した中身も含めて、http / https 以外は資料として扱わない
                val host = Links.webUri(url)?.host?.lowercase(Locale.ROOT) ?: return@forEach
                if (IGNORED_HOSTS.none { host == it || host.endsWith(".$it") }) found.add(url)
            }
            return found.toList()
        }
    }
}
