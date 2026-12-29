package io.github.yrmuq.seika

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.emoji2.bundled.BundledEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import androidx.lifecycle.ViewModel
import androidx.room.Room
import androidx.work.*
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import okhttp3.*
import org.json.JSONArray

class Seika : Application() {
    lateinit var hub: Hub

    override fun onCreate() {
        super.onCreate()
        runCatching {
            EmojiCompat.init(
                BundledEmojiCompatConfig(this).setUseAfterUpdatableSystemFonts(true)
            )
        }
        initLinkMediaCache(this)
        hub = Hub(this)
        hub.start()
    }
}

val Context.hub
    get() = (applicationContext as Seika).hub

data class Incoming(val account: Account, val chat: String, val call: String, val name: String)

class Hub(val app: Application) {
    val nonce by lazy {
        val prefs = app.getSharedPreferences("intents", Context.MODE_PRIVATE)
        prefs.getString("nonce", null)
            ?: uuid().also { prefs.edit().putString("nonce", it).apply() }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val vault = Vault(app)
    val config = Settings(app, scope)
    val db = Room.databaseBuilder(app, Store::class.java, "seika.db").build().cache()
    val listening = Listening(this)
    val recorder = Voice(this)
    val calls = Calls(this)
    val alerts = Alerts(this)
    var accounts by mutableStateOf(emptyList<Account>())
    var active by mutableStateOf<Account?>(null)
    var chats by mutableStateOf(emptyList<Obj>())
    var ownBots by mutableStateOf(emptyList<Obj>())
    var selected by mutableStateOf("")
    var hasOlder by mutableStateOf(false)
    var loadingOlder by mutableStateOf(false)
        private set
    var restoreThrough by mutableStateOf<String?>(null)
    var votesRevision by mutableIntStateOf(0)
    var messages by mutableStateOf(emptyList<Obj>())
    var incoming by mutableStateOf<Incoming?>(null)
    var error by mutableStateOf("")
    var writing by mutableStateOf("")
    var visible by mutableStateOf(false)
    var locked by mutableStateOf(false)
    var ready by mutableStateOf(false)
    var unread by mutableStateOf(mapOf<String, Int>())
    private val sockets = mutableMapOf<String, WebSocket>()
    private val connected = mutableMapOf<String, WebSocket>()
    private val jobs = mutableMapOf<String, Job>()
    private var networkJob: Job? = null
    private val draining = mutableSetOf<Account>()
    private val drainAgain = mutableSetOf<Account>()

    private var typing: Job? = null
    private var listJob: Job? = null
    private var syncJob: Job? = null
    private var syncPending = false
    private var olderPending = false
    private var historyGeneration = 0
    private var lastRead = ""
    private var pendingRead = ""
    var chatRevision by mutableIntStateOf(0)
    val chat
        get() = chats.firstOrNull { it.id == selected }

    fun start() = scope.launch {
        config.load()
        locked = config.hasPin()
        accounts = withContext(Dispatchers.IO) { vault.all().map { Account(it, vault) } }
        choose(accounts.firstOrNull { it.key == config["active"] } ?: accounts.firstOrNull())
        ready = true
        runCatching { observeNetwork(app, ::networkChanged) }
        background()
        accounts.forEach(::requestFlush)
        accounts
            .filter { config.mode(it) == "firebase" }
            .forEach { FirebaseMode.enable(this@Hub, it) }
        WorkManager.getInstance(app)
            .enqueueUniquePeriodicWork(
                "cache",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<Cleanup>(24, TimeUnit.HOURS).build(),
            )
    }

    fun task(block: suspend () -> Unit) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error =
                when (e) {
                    is retrofit2.HttpException -> "[SEIKA-MOB-1001] HTTP ${e.code()}"
                    is java.io.IOException -> ioError(e, needsLocalAccess(app))
                    else -> "[SEIKA-MOB-1003] " + t("Operation failed")
                }
        }
    }

    fun choose(a: Account?) {
        if (active !== a) {
            listening.stop()
            recorder.stop(true)
        }
        open("")
        listJob?.cancel()
        chatRevision++
        active = a
        chats = emptyList()
        ownBots = emptyList()
        config["active"] = a?.key.orEmpty()
        if (a != null)
            listJob = task {
                val cached = cachedRows(a, "chats")
                if (active !== a) return@task
                if (cached != null) chats = cached
                listJob = null
                reload()
            }
    }

    private suspend fun cachedRows(a: Account, slot: String) =
        withContext(Dispatchers.Default) {
            db.get(a.key, slot)?.let { raw ->
                try {
                    JSONArray(raw).objects()
                } catch (_: org.json.JSONException) {
                    null // A damaged cache must not prevent a fresh request.
                }
            }
        }

    fun login(server: String, session: Obj) {
        val old = accounts.find {
            it.server == server && it.uid == session.getJSONObject("user").id
        }
        val a =
            Account(session.noteExpiry().put("server", server).put("installation", old?.key ?: uuid()), vault)
        task {
            if (old == null) a.persist()
            else {
                old.sending.withLock { old.replaceWith(a) }
                disconnect(old)
            }
            accounts = accounts.filterNot { it === old } + a
            choose(a)
            background()
        }
    }

    fun logout(a: Account) = task {
        a.signingOut = true
        WorkManager.getInstance(app).cancelUniqueWork("send/${a.key}")
        alerts.clearAccount(a)
        if (calls.owner === a) calls.end(expectedCall = calls.call)
        listening.stop()
        recorder.stop(true)
        disconnect(a)
        runCatching { a.request("push/device?installation_id=${a.key}", "DELETE") }
        val token = a.sending.withLock { a.forget() }
        if (token != null) runCatching { a.post("auth/logout", json("refresh_token" to token)) }
        alerts.clearAccount(a)
        accounts = accounts - a
        choose(accounts.firstOrNull())
        db.purge(a.key)
        withContext(Dispatchers.IO) {
            AvatarCache.evictAccount(app, a.key)
            File(mediaCacheDir(app), a.key).deleteRecursively()
            File(app.filesDir, a.key).deleteRecursively()
            File(app.cacheDir, a.key).deleteRecursively()
        }
        background()
    }

    fun open(id: String) {
        historyGeneration++
        syncJob?.cancel()
        syncPending = false
        olderPending = false
        hasOlder = false
        loadingOlder = false
        restoreThrough = null
        selected = id
        messages = emptyList()
        lastRead = ""
        pendingRead = ""
        writing = ""
        val a = active ?: return
        if (id.isEmpty()) return
        if (chat?.optBoolean("manual_unread") == true) task { chatAction(a, listOf(id), "open") }
        val generation = historyGeneration
        syncJob = task {
            val cached = cachedRows(a, "history/$id")
            if (generation == historyGeneration && selected == id && active === a) {
                val saved = config[a.key + ".position." + id].substringBefore(':')
                val oldest = cached?.firstOrNull()?.id
                restoreThrough = saved.takeIf { it.isNotBlank() && (oldest == null || it < oldest) }
                if (cached != null) messages = cached
                syncJob = null
                sync()
            }
        }
    }

    private var reloadPending = false

    fun reload() {
        if (listJob?.isActive == true) {
            reloadPending = true
            return
        }
        reloadPending = false
        val a = active ?: return
        val generation = ++chatRevision
        listJob = task {
            try {
                delay(100)
                reloadPending = false
                loadChats(a, generation)
            } finally {
                if (generation == chatRevision && active === a && reloadPending) {
                    listJob = null
                    reload()
                }
            }
        }
    }

    private suspend fun loadChats(a: Account, generation: Int) {
        val list = a.list("chats")
        if (chatRevision != generation) return
        if (active !== a) return
        val incomingById = list.associateBy { it.id }
        val cleared =
            chats
                .filter { old ->
                    val latest = incomingById[old.id]
                    latest == null || old.str("cleared_at") != latest.str("cleared_at")
                }
                .map { it.id }
        if (cleared.isNotEmpty()) {
            clearAlerts(a, cleared)
            clearLocalChats(a, cleared)
            if (active !== a || chatRevision != generation) return
        }
        alerts.syncReads(a, list)
        chats = list
        val bots = runCatching { a.list("bots") }.getOrDefault(ownBots)
        if (a !== active || generation != chatRevision) return
        ownBots = bots
        unread = unread + (a.key to list.sumOf { it.unreadBadge() })
        val cache = withContext(Dispatchers.Default) { JSONArray(list).toString() }
        if (a === active && generation == chatRevision) db.put(Local(a.key, "chats", cache))
    }

    fun sync(older: Boolean = false) {
        val chat = selected.ifBlank {
            return
        }
        val a = active ?: return
        if (older && (!hasOlder || messages.isEmpty() || loadingOlder)) return
        if (syncJob?.isActive == true) {
            if (older) olderPending = true else syncPending = true
            return
        }
        val generation = historyGeneration
        if (older) olderPending = false else syncPending = false
        val previous = messages
        val target = restoreThrough
        loadingOlder = older
        syncJob = task {
            try {
                val result = withContext(Dispatchers.Default) {
                    historyWindow(previous, older, target) { before ->
                        a.list("chats/$chat/messages?limit=101" + (before?.let { "&before=$it" } ?: ""))
                    }
                }
                if (generation != historyGeneration || selected != chat || active !== a) return@task
                hasOlder = result.second
                messages = result.first
                restoreThrough = null
                if (!hasOlder) olderPending = false
                val cache = withContext(Dispatchers.Default) { JSONArray(result.first.takeLast(250)).toString() }
                if (generation == historyGeneration && selected == chat && active === a)
                    db.put(Local(a.key, "history/$chat", cache))
            } finally {
                // A reconnect may have requested a second sync while the first one was failing.
                if (generation == historyGeneration && selected == chat && active === a) {
                    syncJob = null
                    loadingOlder = false
                    if (olderPending && hasOlder) sync(true) else if (syncPending) sync()
                }
            }
        }
    }

    private fun retryRead() {
        if (pendingRead.isNotEmpty()) read(pendingRead)
    }

    fun read(id: String) {
        val a = active ?: return
        val chat = selected
        if (id.isBlank() || chat.isBlank() || !visible || locked) return
        val through = maxOf(id, pendingRead)
        if (through <= lastRead) return
        lastRead = through
        pendingRead = ""
        val generation = historyGeneration
        val socket = connected[a.key]
        task {
            try {
                val receipt = a.post("chats/$chat/read?through=$through")
                if (!a.removed && !a.signingOut) alerts.readThrough(a, chat, receipt.str("at"))
                if (a === active) reload()
            } catch (e: Exception) {
                if (generation == historyGeneration && a === active && chat == selected && lastRead == through) {
                    lastRead = ""
                    if (isRetryable(e)) {
                        pendingRead = through
                        if (connected[a.key] != null && connected[a.key] !== socket) retryRead()
                    }
                }
                throw e
            }
        }
    }

    fun staging(a: Account) = File(app.filesDir, a.key).apply { mkdirs() }

    suspend fun attach(a: Account, uri: Uri): Obj =
        withContext(Dispatchers.IO) {
            val cr = app.contentResolver
            val name =
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                    ?.substringAfterLast('/')
                    ?.takeUnless { it.isBlank() || it in listOf(".", "..") } ?: "file"
            require(!name.contains('\u0000'))
            val file = File(File(staging(a), uuid()).apply { mkdirs() }, name)
            try {
                cr.openInputStream(uri)!!.use { input ->
                    file.outputStream().use { out -> input.copyTo(out) }
                }
                localAttachment(file)
            } catch (e: Exception) {
                file.delete()
                if (e is java.io.IOException) throw LocalFileFailure(e)
                throw e
            }
        }

    fun localAttachment(file: File) =
        json("filename" to file.name, "size_bytes" to file.length(), "local" to file.absolutePath)

    suspend fun enqueue(a: Account, chat: String, draft: Obj) {
        if (a.removed || a.signingOut) return
        val slot = "out/${System.currentTimeMillis()}/${uuid()}"
        val restore = draft.remove("original") as? Obj
        db.stage(Local(a.key, slot, draft.put("chat", chat).toString()), chat, restore?.toString())
        WorkManager.getInstance(app)
            .enqueueUniqueWork(
                "send/${a.key}",
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<Outbox>()
                    .setInputData(workDataOf("account" to a.key))
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                    )
                    .build(),
            )
        if (visible) requestFlush(a)
    }

    fun discard(a: Account, row: Local) = task {
        a.sending.withLock {
            val value = db.get(a.key, row.slot) ?: return@withLock
            if (!row.slot.startsWith("out/")) return@withLock
            db.delete(a.key, row.slot)
            withContext(Dispatchers.IO) {
                for (file in Obj(value).items("attachments")) {
                    val path = file.str("local")
                    if (path.isNotBlank() && isInsideStaging(File(path), staging(a)))
                        File(path).delete()
                }
            }
        }
    }

    // Direct HTTPS can work on a LAN while WorkManager still waits for validated Internet.
    private fun requestFlush(a: Account) {
        if (a.removed || a.signingOut) return
        if (!draining.add(a)) {
            drainAgain.add(a)
            return
        }
        task {
            try {
                do {
                    drainAgain.remove(a)
                    try {
                        withContext(Dispatchers.IO) { flush(a) }
                    } catch (e: Exception) {
                        if (!isRetryable(e)) throw e
                        // Keep the durable worker scheduled for another attempt.
                    }
                } while (a in drainAgain)
            } finally {
                draining.remove(a)
                drainAgain.remove(a)
            }
        }
    }

    suspend fun flush(a: Account, retry: Boolean = false, only: String? = null) {
        for (row in db.queue(a.key)) {
            if (only != null && only != row.slot) continue
            a.sending.withLock {
                if (a.removed || a.signingOut) return
                val draft = Obj(db.get(a.key, row.slot) ?: return@withLock)
                if (only == null && !retry && draft.has("failure")) return@withLock
                if (draft.str("failure") == "review-edit" && only == null) return@withLock
                draft.remove("failure")
                try {
                    deliver(a, row, draft, manual = only != null)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    val failure = permanentFailure(e) ?: throw e
                    val detail =
                        if (e is retrofit2.HttpException) serverErrorCode(e) ?: failure
                        else failure
                    db.put(row.copy(value = draft.put("failure", detail).toString()))
                    error = "[SEIKA-MOB-1004] " + t("Message pending") + " ($detail)"
                }
            }
        }
    }

    private suspend fun deliver(a: Account, row: Local, draft: Obj, manual: Boolean) {
        val chat = draft.getString("chat")
        val files = draft.items("attachments")
        val ids = files.map { f ->
            val uploaded = f.optLong("uploaded_at", row.slot.substringAfter('/').substringBefore('/').toLongOrNull() ?: 0L)
            if (f.str("local").isNotBlank() && System.currentTimeMillis() - uploaded >= TimeUnit.DAYS.toMillis(7)) {
                f.remove("id")
            }
            f.id.ifBlank {
                val file = File(f.getString("local"))
                require(isInsideStaging(file, staging(a)))
                val id = a.upload(chat, file).getString("id")
                f.put("id", id).put("uploaded_at", System.currentTimeMillis())
                db.put(row.copy(value = draft.toString()))
                id
            }
        }
        val edit = draft.str("edit")
        val route = "chats/$chat/messages" + if (edit.isEmpty()) "" else "/$edit"
        val shares =
            JSONArray(
                draft.items("shares").map { json("kind" to it.str("kind"), "id" to it.id) }
            )
        val body =
            json(
                "client_id" to receiptId(row.slot),
                "body" to draft.str("body").ifBlank { draft.str("content") },
                "attachments" to JSONArray(ids),
                "shares" to shares,
                "reply" to
                    draft
                        .optString("reply")
                        .ifBlank { draft.optString("reply_to") }
                        .takeIf { it.isNotBlank() },
            )
        if (edit.isBlank()) {
            a.request(route, "POST", body)
        } else {
            // A PATCH may have committed even if the response was lost. Check before replay.
            val remote = if (!manual && draft.optBoolean("attempted"))
                a.list("chats/$chat/messages?id=$edit").singleOrNull()
            else null
            val status = editRetry(draft, body, remote, manual)
            if (status == EditRetry.Review) {
                db.put(row.copy(value = draft.put("failure", "review-edit").toString()))
                error = "[SEIKA-MOB-1004] " + t("Check the latest message before retrying this edit")
                return
            }
            if (status == EditRetry.Send) {
                db.put(row.copy(value = draft.put("attempted", true).toString()))
                a.request(route, "PATCH", body)
            }
        }
        db.delete(a.key, row.slot)
        files.map { it.str("local") }.filter { it.isNotBlank() }.forEach { File(it).delete() }
        withContext(Dispatchers.Main) {
            if (a === active) {
                reload()
                if (chat == selected) sync()
            }
        }
    }

    fun networkChanged() {
        if (!ready) return
        networkJob?.cancel()
        accounts.forEach(::disconnect)
        networkJob = scope.launch {
            delay(200)
            withContext(Dispatchers.IO) { dropIdleConnections() }
            updateSockets()
            // Some reverse proxies forward HTTPS even when the WebSocket upgrade fails.
            val a = active ?: return@launch
            delay(2_000)
            if (visible && active === a && connected[a.key] == null) {
                reload()
                sync()
                retryRead()
                requestFlush(a)
            }
        }
    }

    fun background() {
        updateSockets()
        if (visible) retryRead()
        alerts.service()
    }

    private fun updateSockets() {
        for (a in accounts) {
            if (a.removed || a.signingOut || (!visible && config.mode(a) != "websocket" && calls.owner !== a))
                disconnect(a)
            else {
                if (visible && sockets[a.key] == null) jobs.remove(a.key)?.cancel()
                connect(a)
            }
        }
    }

    private fun disconnect(a: Account) {
        jobs.remove(a.key)?.cancel()
        connected.remove(a.key)
        sockets.remove(a.key)?.cancel()
    }

    private fun connect(a: Account) {
        if (jobs[a.key]?.isActive == true) return
        jobs[a.key] = scope.launch {
            var wait = 1000L
            while (isActive && !a.removed && !a.signingOut) {
                try {
                    a.prepareSocket()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(60000)
                    continue
                }
                ensureActive()
                if (a.removed || a.signingOut) break
                val done = CompletableDeferred<Int>()
                val ws =
                    a.socket(
                        object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                scope.launch opened@ {
                                    if (sockets[a.key] !== webSocket || a.removed || a.signingOut) return@opened
                                    connected[a.key] = webSocket
                                    wait = 1000L
                                    if (a === active) {
                                        reload()
                                        sync()
                                        retryRead()
                                    } else refreshUnread(a)
                                    requestFlush(a)
                                }
                            }

                            override fun onFailure(
                                webSocket: WebSocket,
                                t: Throwable,
                                response: Response?,
                            ) {
                                done.complete(response?.code ?: 0)
                            }

                            override fun onClosing(
                                webSocket: WebSocket,
                                code: Int,
                                reason: String,
                            ) {
                                done.complete(code)
                            }

                            override fun onMessage(webSocket: WebSocket, text: String) {
                                scope.launch message@ {
                                    if (sockets[a.key] !== webSocket || a.removed || a.signingOut) return@message
                                    val obj = runCatching { Obj(text) }.getOrNull() ?: return@message
                                    event(
                                        a,
                                        obj.str("type"),
                                        obj.optJSONObject("payload") ?: return@message,
                                    )
                                }
                            }
                        }
                    )
                sockets[a.key] = ws
                val why = done.await()
                if (sockets[a.key] !== ws) break
                sockets.remove(a.key)
                connected.remove(a.key)
                ws.cancel()
                if (why == 401) runCatching { a.refreshSocket(ws) }
                delay(wait)
                wait = (wait * 2).coerceAtMost(60000)
            }
        }
    }

    fun event(a: Account, type: String, p: Obj) {
        if (a.removed || a.signingOut) return
        val id = p.str("chat_id")
        val current = a === active && selected == id
        when (type) {
            "presence.changed" -> {
                if (a === active) chats = applyPresence(chats, p)
                return
            }
            "profile.updated" -> {
                a.gender = p.str("gender")
                a.user.put("gender", a.gender)
                task { a.persist() }
                return
            }
            "call.stop_screen" ->
                if (calls.owner === a && calls.call == p.str("call_id")) calls.share(null)
            "call.ringing" -> alerts.ring(a, id, p.str("call_id"), p.str("caller_name"))
            "vote.created", "vote.updated", "vote.resolved" -> {
                if (current) votesRevision++
            }
            "call.answered",
            "call.ended" -> {
                alerts.cancelCall(a, p.str("call_id"), type == "call.ended")
                if (type == "call.ended" && calls.owner === a && calls.call == p.str("call_id"))
                    task { calls.end(expectedCall = p.str("call_id")) }
            }
            "chat.typing" -> {
                if (current) {
                    writing = p.str("action")
                    typing?.cancel()
                    typing = scope.launch {
                        delay(4500)
                        writing = ""
                    }
                }
                return
            }
            "chat.preferences" -> {
                val keys = p.optJSONArray("chat_ids") ?: return
                val ids = List(keys.length()) { keys.getString(it) }
                val action = p.str("action")
                if (action == "delete" || (action == "mute" && p.optLong("seconds") != 0L))
                    clearAlerts(a, ids)
                if (action == "delete") task { clearLocalChats(a, ids) }
            }
            "chat.read" -> if (p.str("user_id") == a.uid) alerts.readThrough(a, id, p.str("at"))
            "message.created" ->
                if (p.str("sender_user_id") != a.uid && p.optJSONObject("call_history") == null) {
                    alerts.message(a, id, p.id, priority = p.str("priority"),
                        collapse = p.str("collapse"), bypassMute = p.optBoolean("bypass_mute"),
                        createdAt = p.str("created_at"))
                }
        }
        if (a === active) {
            reload()
            if (type == "sync.required" || (current && (type.startsWith("message.") || type.startsWith("call.")))) sync()
        } else refreshUnread(a)
    }

    private fun refreshUnread(a: Account) = task {
        val list = a.list("chats")
        if (a.removed || a.signingOut || a === active) return@task
        alerts.syncReads(a, list)
        unread = unread + (a.key to list.sumOf { it.unreadBadge() })
    }
}

// Keep the enqueue time and 74 random bits stable across retries and upgrades.
internal fun receiptId(slot: String): String {
    val millis = slot.substringAfter('/').substringBefore('/').toLong()
    val random = java.util.UUID.fromString(slot.substringAfterLast('/'))
    return java.util.UUID(
        (millis shl 16) or 0x7000L or (random.mostSignificantBits and 0xfffL),
        random.leastSignificantBits,
    ).toString()
}

// Rebuild the visible window up to the oldest cached ID, including any offline gap.
internal suspend fun historyWindow(
    previous: List<Obj>,
    older: Boolean,
    restoreThrough: String? = null,
    page: suspend (String?) -> List<Obj>,
): Pair<List<Obj>, Boolean> {
    val oldest = previous.firstOrNull()?.id
    val boundary = if (older) oldest else listOfNotNull(oldest, restoreThrough).minOrNull()
    var before = if (older) boundary else null
    val pages = ArrayDeque<List<Obj>>()
    if (older) pages.addFirst(previous)
    while (true) {
        // The extra row distinguishes a full last page from a page with older messages.
        val window = page(before)
        val more = window.size > 100
        val batch = window.takeLast(100)
        val first = batch.firstOrNull()?.id
        check(before == null || first == null || first < before)
        if (older || !more || boundary == null || first == null || first <= boundary) {
            // A refresh crossing the boundary by one row must not append a whole older page.
            val kept = if (!older && restoreThrough == null && boundary != null && pages.isNotEmpty())
                batch.dropWhile { it.id < boundary }
            else batch
            pages.addFirst(kept)
            return pages.flatten().distinctBy { it.id } to (more || kept.size < batch.size)
        }
        pages.addFirst(batch)
        before = first
    }
}

internal fun isInsideStaging(file: File, dir: File): Boolean =
    file.canonicalFile.toPath().startsWith(dir.canonicalFile.toPath())

private fun serverErrorCode(e: retrofit2.HttpException): String? =
    runCatching {
        val raw = e.response()?.errorBody()?.string().orEmpty()
        Obj(raw).optString("code").takeIf { it.matches(Regex("SEIKA-SRV-\\d+")) }
    }
        .getOrNull()

internal enum class EditRetry { Send, Delivered, Review }

internal fun editRetry(draft: Obj, body: Obj, remote: Obj?, manual: Boolean): EditRetry {
    if (manual || !draft.optBoolean("attempted")) return EditRetry.Send
    if (remote == null || remote.id != draft.str("edit")) return EditRetry.Review
    val ids = body.getJSONArray("attachments")
    val matches = remote.str("body") == body.str("body") &&
        remote.items("attachments").map { it.id } == List(ids.length()) { ids.getString(it) } &&
        remote.items("shares").map { it.str("kind") to it.id } ==
            body.items("shares").map { it.str("kind") to it.id }
    if (matches) return EditRetry.Delivered
    if (draft.has("edit_version") && remote.str("edited_at") == draft.str("edit_version"))
        return EditRetry.Send
    return EditRetry.Review
}

internal fun isRetryable(e: Exception): Boolean =
    when (e) {
        is java.io.FileNotFoundException, is LocalFileFailure -> false
        is java.io.IOException -> true
        is retrofit2.HttpException -> e.code() >= 500 || e.code() in listOf(408, 429)
        else -> false
    }

fun permanentFailure(e: Exception): String? =
    when (e) {
        is java.io.FileNotFoundException -> "file"
        is retrofit2.HttpException ->
            if (e.code() in 400..499 && e.code() !in listOf(408, 429)) e.code().toString() else null
        is IllegalArgumentException,
        is org.json.JSONException -> "draft"
        else -> null
    }

class Outbox(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val hub = applicationContext.hub
        while (!hub.ready) delay(100)
        val a =
            hub.accounts.find { it.key == inputData.getString("account") }
                ?: return Result.success()
        return try {
            hub.flush(a)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            Result.retry()
        } catch (e: retrofit2.HttpException) {
            if (isRetryable(e)) Result.retry()
            else {
                val detail = serverErrorCode(e) ?: e.code().toString()
                hub.error = "[SEIKA-MOB-1004] " + t("Message pending") + " ($detail)"
                Result.failure()
            }
        } catch (e: Exception) {
            hub.error = "[SEIKA-MOB-1004] " + t("Message pending") + " (${e.javaClass.simpleName})"
            Result.failure()
        }
    }
}

class Cleanup(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val h = applicationContext.hub
        while (!h.ready) delay(100)
        val days = h.config.number("days", 30)
        val limit = h.config.number("gb", 5).toLong() * 1024 * 1024 * 1024
        val cutoff = System.currentTimeMillis() - days * 86400000L
        fun prune(root: File) {
            if (!root.exists()) return
            var total = 0L
            root
                .walkTopDown()
                .filter { it.isFile }
                .sortedByDescending { it.lastModified() }
                .forEach {
                    total += it.length()
                    if ((days > 0 && it.lastModified() < cutoff) || (limit > 0 && total > limit)) {
                        it.delete()
                    }
                }
        }
        h.accounts.forEach { a ->
            prune(File(mediaCacheDir(applicationContext), a.key))
            prune(File(applicationContext.cacheDir, a.key))
        }
        prune(File(mediaCacheDir(applicationContext), "external_media"))
        return Result.success()
    }
}

fun applyPresence(chats: List<Obj>, event: Obj): List<Obj> {
    val id = event.str("user_id")
    if (id.isEmpty() || !event.has("online")) return chats
    return chats.map { chat ->
        if (
            chat.str("kind") != "direct" ||
                chat.optBoolean("is_bot_dm") ||
                chat.items("members").none { it.str("user_id") == id }
        )
            return@map chat
        // New JSON objects make the update observable without mutating cached rows.
        val changed = Obj(chat.toString())
        val peer = changed.items("members").first { it.str("user_id") == id }
        for (field in listOf("online", "last_seen_at", "last_seen_form")) {
            if (event.has(field)) peer.put(field, event.opt(field))
        }
        changed
    }
}

class MobileModel : ViewModel() {
    var settings by mutableStateOf(false)
    var adding by mutableStateOf(false)
    var find by mutableStateOf(false)
}
