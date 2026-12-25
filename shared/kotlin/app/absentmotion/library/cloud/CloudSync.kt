package app.absentmotion.library.cloud

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.R
import app.absentmotion.effects.AddedEffectStore
import app.absentmotion.export.safeName
import app.absentmotion.export.writeProjectPackage
import app.absentmotion.globalState
import app.absentmotion.i18n.AppText
import app.absentmotion.library.MediaAccess
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.WorkLog
import app.absentmotion.library.contentHash
import app.absentmotion.library.modelFolder
import app.absentmotion.library.projectScene
import app.absentmotion.media.VideoProxies
import app.absentmotion.media.mediaVersion
import app.absentmotion.model.Scene
import app.absentmotion.model.mapMediaUris
import app.absentmotion.model.mediaName
import app.absentmotion.model.storedMediaUris
import app.absentmotion.platform.Context
import app.absentmotion.platform.MobileData
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.platform.Toast
import app.absentmotion.platform.Uri
import app.absentmotion.ui.home.DeviceSend
import app.absentmotion.ui.home.sendDeviceName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

enum class CloudProblem { Offline, DriveFull, NoRoom, SignInAgain, DriveOff, Other }

class CloudView(
    val signedIn: Boolean = false, val email: String = "", val signingIn: Boolean = false, val work: CloudWork = CloudWork.Idle,
    val done: Long = 0, val total: Long = 0, val problem: CloudProblem? = null, val synced: Boolean = false, val projects: Int = 0,
)

/** What only a phone needs for a sign-in: there the system may close the app while the browser is in front. */
interface CloudHost {
    /** Opens Google's page over the app; false if it could not. */
    fun open(context: Context, address: String): Boolean
    /** Asks the system to leave the app running for as long as the browser is waited for. */
    fun waiting(on: Boolean)
    /** Brings the app to the front again. */
    fun back()
}

/** Where Google is, and as whom the app comes there; tests have their own. */
internal class CloudPlaces(
    val client: GoogleClient? = null, val page: String = GoogleSignIn.PAGE, val tokens: String = GoogleSignIn.TOKENS, val drive: String = DriveApi.BASE,
)

/** Projects on all devices of one Google account: sign-in, and when the exchange runs. */
object CloudSync {
    var view by globalState { mutableStateOf(CloudView()) }
        private set
    /** Whether this build knows the app's entry at Google. */
    var available by globalState { mutableStateOf(false) }
        private set

    /** Shows the settings in a given state, for tests. */
    internal fun pretend(view: CloudView) { available = true; this.view = view }

    private const val MOBILE = "cloudMobile"
    private const val POLL_MS = 40_000L
    private const val PERIOD_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bell = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var app: Context? = null
    @Volatile private var client: GoogleClient? = null
    @Volatile private var openId: () -> String? = { null }
    @Volatile private var engine: CloudEngine? = null
    @Volatile private var shown = false
    private var running: Job? = null
    private var signing: Job? = null
    private var signIn: GoogleSignIn? = null
    @Volatile var host: CloudHost? = null
    @Volatile internal var places = CloudPlaces()

    fun install(context: Context, open: () -> String?) {
        openId = open
        resume(context)
    }

    /** Goes on with what was under way when the app was closed; also without a window, for a sign-in. */
    fun resume(context: Context) {
        if (app != null) return
        val app = context.applicationContext
        this.app = app
        scope.launch {
            client = places.client ?: withContext(Dispatchers.IO) { runCatching { app.assets.open("google.txt").use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()?.let(GoogleClient::parse) }
            available = client != null
            val account = withContext(Dispatchers.IO) { Account.read(folder(app)) }
            val client = client
            val mark = withContext(Dispatchers.IO) { readMark(app) }
            when {
                client != null && mark != null && signing == null -> { view = CloudView(signingIn = true); await(app, client, mark) {} }
                else -> { if (signing == null) host?.waiting(false); if (client != null && account != null && signing == null) start(app, account) }
            }
        }
    }

    /** Tells whether the app is on the screen: other devices' changes are looked for only then. */
    fun visible(on: Boolean) {
        shown = on
        if (on) bell.trySend(Unit) else engine?.let { it.flush(); bell.trySend(Unit) }
    }

    /** Before the app closes: the last changes of the projects go out, if there is a connection; the files go on next time. */
    suspend fun finish(atMostMs: Long = 10_000) {
        val engine = engine ?: return
        engine.flush()
        bell.trySend(Unit)
        withTimeoutOrNull(atMostMs) { while (engine.owes && view.problem == null) delay(100) }
    }

    fun saved(id: String) { engine?.let { it.touched(id); bell.trySend(Unit) } }

    fun opened(id: String, scene: Scene) {
        val engine = engine ?: return
        scope.launch(Dispatchers.Default) { runCatching { engine.opened(id, contentHash(scene.toXml())) } }
    }

    /** Names of the files in [scene] that are here only as small copies. */
    fun small(scene: Scene): List<String> {
        val waiting = engine?.waiting ?: return emptyList()
        return if (waiting.isEmpty()) emptyList() else scene.node.storedMediaUris().filter { it in waiting }.map(scene::mediaName)
    }

    fun mobileOriginals(context: Context): Boolean = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(MOBILE, false)

    fun setMobileOriginals(context: Context, on: Boolean) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(MOBILE, on).apply()
        bell.trySend(Unit)
    }

    fun syncNow() { engine?.flush(); bell.trySend(Unit) }

    fun signIn(context: Context, openPage: (String) -> Unit) {
        val app = app ?: return
        val client = client ?: return
        val open = { address: String -> if (host?.open(context, address) != true) openPage(address) }
        // The page that is already open somewhere must go on working, so the same one is shown again.
        signIn?.takeIf { view.signingIn }?.let { return open(it.address) }
        stopSigning()
        view = CloudView(signingIn = true)
        await(app, client, null, open)
    }

    private fun await(app: Context, client: GoogleClient, mark: SignInMark?, open: (String) -> Unit) {
        signing = scope.launch {
            var cameBack = false
            try {
                val asked = withContext(Dispatchers.IO) { GoogleSignIn(client, ::page, places.page, places.tokens, mark).also { writeMark(app, it.mark) } }
                signIn = asked
                WorkLog.add(if (mark == null) "cloud: the sign-in page opens" else "cloud: the app was closed during the sign-in, waiting for the browser again")
                host?.waiting(true)
                open(asked.address)
                val account = withContext(Dispatchers.IO) {
                    val tokens = asked.finish {
                        cameBack = true
                        WorkLog.add("cloud: the browser came back after ${(System.currentTimeMillis() - asked.mark.began) / 1000} s")
                    }
                    val email = DriveApi({ tokens.access }, places.drive).account().email
                    val folder = folder(app)
                    // Another account knows nothing of what this one holds.
                    if (Account.read(folder, signedOut = true)?.email.let { it != null && it != email }) listOf("state.json", "incoming", "work").forEach { File(folder, it).deleteRecursively() }
                    Account(tokens.refresh, email).also { it.write(folder) }
                }
                WorkLog.add("cloud: signed in")
                ended(app, cameBack)
                start(app, account)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                WorkLog.add("cloud: sign-in failed, ${short(e)}")
                ended(app, cameBack)
                view = CloudView()
                if (cameBack || shown) Toast.makeText(app, AppText.get(when {
                    e is CloudFailure && e.driveOff -> R.string.cloud_state_drive_off
                    e is SignInRefused || e is java.net.SocketTimeoutException -> R.string.cloud_sign_cancelled
                    else -> R.string.cloud_sign_failed
                }), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The sign-in is over, well or not: its address closes a little later, for a page that is being shown or loaded again. */
    private fun ended(app: Context, cameBack: Boolean) {
        val asked = signIn
        signIn = null
        signing = null
        markFile(app).delete()
        asked?.let { server -> scope.launch { delay(5_000); withContext(Dispatchers.IO) { runCatching { server.close() } } } }
        if (cameBack && !shown) host?.back()
        host?.waiting(false)
    }

    fun cancelSignIn() {
        if (signing != null) WorkLog.add("cloud: the sign-in was cancelled in the app")
        stopSigning()
        view = CloudView()
    }

    private fun stopSigning() {
        signing?.cancel()
        signing = null
        signIn?.let { server -> scope.launch(Dispatchers.IO) { runCatching { server.close() } } }
        signIn = null
        app?.let { markFile(it).delete() }
        host?.waiting(false)
    }

    private fun markFile(app: Context) = File(folder(app), "signin.json")

    private fun writeMark(app: Context, mark: SignInMark) {
        ownFile(markFile(app), JSONObject().put("port", mark.port).put("state", mark.state).put("verifier", mark.verifier).put("began", mark.began).toString())
    }

    private fun readMark(app: Context): SignInMark? = runCatching {
        val json = JSONObject(markFile(app).readText())
        SignInMark(json.getInt("port"), json.getString("state"), json.getString("verifier"), json.getLong("began"))
            .takeIf { System.currentTimeMillis() - it.began in 0 until GoogleSignIn.LASTS_MS } ?: null.also { markFile(app).delete() }
    }.getOrNull()

    /** Writes a file that only this user of the device can read. */
    private fun ownFile(file: File, text: String) {
        val folder = file.parentFile ?: return
        folder.mkdirs()
        val temp = File(folder, file.name + ".tmp")
        temp.delete()
        temp.createNewFile()
        temp.setReadable(false, false)
        temp.setReadable(true, true)
        temp.writeText(text)
        java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    fun signOut() {
        val app = app ?: return
        val old = running
        running = null
        engine = null
        view = CloudView()
        scope.launch(Dispatchers.IO) {
            old?.cancel()
            val folder = folder(app)
            val account = Account.read(folder)
            account?.signedOut()?.write(folder)
            account?.let { runCatching { GoogleSignIn.revoke(it.refresh) } }
        }
    }

    private fun page(ok: Boolean): String {
        val text = AppText.get(if (ok) R.string.cloud_page_done else R.string.cloud_page_cancelled)
        return "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><body style='font:18px system-ui;display:grid;place-items:center;min-height:90vh;margin:0 24px;text-align:center'><p>" +
            text.replace("&", "&amp;").replace("<", "&lt;") + "</p>"
    }

    private fun folder(app: Context) = File(app.filesDir, "cloud")

    private class Account(val refresh: String, val email: String) {
        fun signedOut() = Account("", email)

        fun write(folder: File) = ownFile(File(folder, "account.json"), JSONObject().put("refresh", refresh).put("email", email).toString())

        companion object {
            fun read(folder: File, signedOut: Boolean = false): Account? = runCatching { JSONObject(File(folder, "account.json").readText()) }.getOrNull()
                ?.let { Account(it.optString("refresh"), it.optString("email")) }?.takeIf { signedOut || it.refresh.isNotEmpty() }
        }
    }

    private class Access(private val client: GoogleClient, private val refresh: String) {
        private var tokens: GoogleTokens? = null

        @Synchronized fun get(renew: Boolean): String {
            tokens?.takeIf { !renew && it.until > System.currentTimeMillis() }?.let { return it.access }
            return try { GoogleSignIn.renew(client, refresh, places.tokens).also { tokens = it }.access } catch (e: CloudFailure) { throw if (e.reason == "invalid_grant") CloudFailure(401, e.reason) else e }
        }
    }

    private fun start(app: Context, account: Account) {
        val client = client ?: return
        running?.cancel()
        view = CloudView(signedIn = true, email = account.email)
        running = scope.launch(Dispatchers.IO) {
            val job = coroutineContext.job
            val mark = File(folder(app), "device.txt")
            val device = runCatching { mark.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString().also { folder(app).mkdirs(); mark.writeText(it) }
            val access = Access(client, account.refresh)
            var drawn = 0L
            val engine = CloudEngine(
                folder(app), CloudFiles(app, { openId() }, { !job.isActive }), DriveApi(access::get, places.drive), CloudDevice(device, sendDeviceName(app), PlatformFeatures.desktop),
                news = { scope.launch { tell(app, it) } },
                progress = { p ->
                    val now = System.currentTimeMillis()
                    if (p.work != view.work || p.done >= p.total || now - drawn > 500) { drawn = now; show(job, account, p.work, p.done, p.total, null) }
                },
                checkStop = { job.ensureActive() },
            )
            this@CloudSync.engine = engine
            try { run(engine, job, account) } finally { if (this@CloudSync.engine === engine) this@CloudSync.engine = null }
        }
    }

    private fun show(job: Job, account: Account, work: CloudWork, done: Long, total: Long, problem: CloudProblem?, synced: Boolean = view.synced) {
        scope.launch { if (job.isActive) view = CloudView(true, account.email, false, work, done, total, problem, synced, engine?.shared ?: 0) }
    }

    private suspend fun run(engine: CloudEngine, job: Job, account: Account) {
        var failures = 0
        while (true) {
            while (DeviceSend.importer == null || !shown && !engine.hurried() && !engine.busy) { bell.receive(); if (!shown) delay(PERIOD_MS) }
            var wait = POLL_MS
            try {
                if (engine.pass()) wait = 0
                failures = 0
                show(job, account, CloudWork.Idle, 0, 0, null, synced = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val problem = when {
                    e is CloudFailure && e.signedOut -> CloudProblem.SignInAgain
                    e is CloudFailure && e.full -> CloudProblem.DriveFull
                    e is CloudFailure && e.driveOff -> CloudProblem.DriveOff
                    e is CloudEngine.NoRoom -> CloudProblem.NoRoom
                    e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketException || e is java.net.SocketTimeoutException -> CloudProblem.Offline
                    else -> CloudProblem.Other
                }
                if (problem != CloudProblem.Offline || failures == 0) WorkLog.add("cloud: stopped, ${short(e)}")
                show(job, account, CloudWork.Idle, 0, 0, problem)
                failures++
                if (problem == CloudProblem.SignInAgain) return
                if (e !is IOException) android.util.Log.w("AMCloud", "a round failed", e)
                wait = minOf(5_000L shl minOf(failures, 6), 300_000L)
            }
            // A save rings the bell; a project is sent once it rests for a moment.
            val until = System.currentTimeMillis() + wait
            while (System.currentTimeMillis() < until && !(failures == 0 && engine.hurried())) {
                val left = until - System.currentTimeMillis()
                if (engine.restless) delay(minOf(PERIOD_MS, left.coerceAtLeast(1))) else if (withTimeoutOrNull(left.coerceAtLeast(1)) { bell.receive() } != null && !engine.restless) break
            }
        }
    }

    private fun short(e: Throwable): String = if (e is CloudFailure) "Google ${e.code} ${e.reason}" + (if (e.driveOff) ", the Google Drive API is off for this app at Google" else "") else e.javaClass.simpleName

    private fun tell(app: Context, news: CloudNews) {
        val text = when (news) {
            is CloudNews.Arrived -> { DeviceSend.changed(); AppText.get(R.string.cloud_arrived, news.title) }
            is CloudNews.KeptBoth -> { DeviceSend.changed(); AppText.get(R.string.cloud_both, news.title, news.copy) }
            is CloudNews.Newer -> AppText.get(R.string.cloud_newer, news.title)
        }
        WorkLog.add("cloud: ${news.javaClass.simpleName}")
        Toast.makeText(app, text, Toast.LENGTH_LONG).show()
    }
}

/** The app's projects and files for the exchange. */
internal class CloudFiles(private val app: Context, private val openId: () -> String?, private val stopped: () -> Boolean) : CloudProjects {
    private val store = ProjectStore(app)
    private val access = MediaAccess.forApp(app)

    private fun scene(id: String): Scene = store.load(id) ?: throw IOException("A project cannot be read")

    override fun exists(id: String) = store.exists(id)
    override fun stamp(id: String) = store.revision(id)?.let { "${it.size()}:${it.lastModifiedTime().toMillis()}" }
    override fun hash(id: String) = store.text(id)?.let(::contentHash)
    override fun isOpen(id: String) = openId() == id

    override fun media(id: String): List<CloudMedia> = files(scene(id))

    private fun files(scene: Scene) = scene.node.storedMediaUris().filter { access.allows(it) && modelFolder(it) == null }.map { uri ->
        val media = scene.media(uri)
        val name = scene.mediaName(uri)
        CloudMedia(uri, name, media?.type?.takeIf { it.isNotEmpty() } ?: java.net.URLConnection.guessContentTypeFromName(name).orEmpty(),
            media?.size?.takeIf { it > 0 } ?: runCatching { File(java.net.URI(uri)).length() }.getOrDefault(0L))
    }

    override suspend fun pack(id: String, names: Map<String, String>, out: File): CloudPacked {
        val scene = scene(id)
        val named = scene.node.mapMediaUris { names[it] ?: it }
        val light = Scene(named.copy(children = named.children.map { if (it.name == "media" && it["uri"].orEmpty().startsWith(CloudEngine.NAME)) it.with("size", null).with("missing", null) else it }))
        out.outputStream().use { writeProjectPackage(light, it, access, { null }, null, AddedEffectStore(app.filesDir).bundled(scene)) {} }
        return CloudPacked(scene.title, files(scene))
    }

    override suspend fun unpack(pack: File): String {
        val importer = DeviceSend.importer ?: throw IOException("The app is closing")
        return withContext(Dispatchers.Main) { importer(pack) }.singleOrNull()?.id ?: throw IOException("A project did not open")
    }

    override fun link(id: String, links: Map<String, CloudLink>) {
        val scene = projectScene(store.text(id) ?: throw IOException("A project did not open")) ?: throw IOException("A project did not open")
        val placed = scene.node.mapMediaUris { uri -> links[uri.removePrefix(MediaAccess.BLOCKED)]?.uri ?: uri }
        val byUri = links.values.associateBy { it.uri }
        store.save(id, Scene(placed.copy(children = placed.children.map { node ->
            val link = node["uri"]?.takeIf { node.name == "media" }?.let(byUri::get)
            if (link == null) node else node.with("size", link.size.takeIf { it > 0 }?.toString()).with("missing", if (link.present) null else "true")
        })))
    }

    override fun arrived(id: String, uri: String) {
        val scene = projectScene(store.text(id) ?: return) ?: return
        store.save(id, Scene(scene.node.copy(children = scene.node.children.map { if (it.name == "media" && it["uri"] == uri) it.with("missing", null) else it })))
    }

    override suspend fun replace(id: String, from: String): Boolean {
        if (withContext(Dispatchers.Main) { isOpen(id) }) return false
        store.replaceWith(id, from)
        return true
    }

    override fun rename(id: String, title: String) { store.text(id)?.let(::projectScene)?.let { store.save(id, it.withTitle(title)) } }
    override fun delete(id: String) = store.delete(id)

    override fun fileFor(id: String, name: String): File {
        val clean = safeName(name)
        val end = clean.substringAfterLast('.', "").take(8)
        return File(File(store.mediaDir(id), "cloud"), if (end.isEmpty()) clean.take(90) else clean.substringBeforeLast('.').take(80) + "." + end)
    }

    override fun thumbnail(id: String) = store.thumbnailFile(id)
    override fun version(uri: String) = if (access.allows(uri)) mediaVersion(app, uri) else null
    override fun open(uri: String): InputStream? = if (access.allows(uri)) runCatching { app.contentResolver.openInputStream(Uri.parse(uri)) }.getOrNull() else null
    override fun light(media: CloudMedia, out: File) = VideoProxies.lightCopy(app, media.uri, out, stopped)
    override fun freeBytes() = app.filesDir.usableSpace
    override fun bigFiles() = !MobileData.only() || CloudSync.mobileOriginals(app)
    override fun copyTitle(title: String, fromComputer: Boolean) = AppText.get(if (fromComputer) R.string.send_copy_computer else R.string.send_copy_phone, title)
}
