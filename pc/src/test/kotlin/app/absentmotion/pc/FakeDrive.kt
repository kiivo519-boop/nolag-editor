package app.absentmotion.pc

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/** A stand-in for the few addresses of Google Drive that the exchange uses. */
internal class FakeDrive : AutoCloseable {
    class Entry(val id: String, var name: String, var properties: JSONObject, var bytes: ByteArray, var modified: Long = System.currentTimeMillis())
    class Session(val name: String, val properties: JSONObject, val size: Long, var held: ByteArray = ByteArray(0))

    val files = LinkedHashMap<String, Entry>()
    val sessions = LinkedHashMap<String, Session>()
    val asked = ArrayList<String>()
    /** Cuts the line after this many more upload bytes. */
    @Volatile var cutAfter = Long.MAX_VALUE
    @Volatile var token = "good"
    private val ids = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { runCatching { handle(it) }.onFailure { e -> if (e !is Cut) e.printStackTrace() }; it.close() }
        start()
    }
    val base = "http://127.0.0.1:${server.address.port}"
    private class Cut : RuntimeException()

    @Synchronized private fun handle(x: HttpExchange) {
        val path = x.requestURI.path
        val asked = x.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        this.asked += x.requestMethod + " " + path
        if (!path.startsWith("/session/") && x.requestHeaders.getFirst("Authorization") != "Bearer $token") return x.answer(401, "{\"error\":{\"errors\":[{\"reason\":\"authError\"}]}}")
        when {
            path == "/drive/v3/about" -> x.answer(200, "{\"user\":{\"emailAddress\":\"someone@example.com\"},\"storageQuota\":{\"limit\":\"100\",\"usage\":\"40\"}}")
            path == "/drive/v3/files" && x.requestMethod == "GET" -> x.answer(200, JSONObject().put("files", JSONArray(files.values.map(::json))).toString())
            path == "/drive/v3/files" -> x.answer(200, json(JSONObject(x.requestBody.readBytes().toString(Charsets.UTF_8)).let { add(it.getString("name"), it.getJSONObject("appProperties"), ByteArray(0)) }).toString())
            path.startsWith("/drive/v3/files/") -> {
                val file = files[path.substringAfterLast('/')] ?: return x.answer(404, "{}")
                val from = x.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                x.sendResponseHeaders(if (from > 0) 206 else 200, (file.bytes.size - from).toLong())
                x.responseBody.write(file.bytes, from, file.bytes.size - from)
            }
            path.startsWith("/upload/") && asked["uploadType"] == "multipart" -> {
                val body = x.requestBody.readBytes()
                val mark = x.requestHeaders.getFirst("Content-Type").substringAfter("boundary=")
                val text = body.toString(Charsets.ISO_8859_1)
                val first = text.indexOf("\r\n\r\n") + 4
                val about = JSONObject(body.copyOfRange(first, text.indexOf("\r\n--$mark", first)).toString(Charsets.UTF_8))
                val second = text.indexOf("\r\n\r\n", text.indexOf("\r\n--$mark", first)) + 4
                val bytes = body.copyOfRange(second, text.lastIndexOf("\r\n--$mark--"))
                val id = path.removePrefix("/upload/drive/v3/files").removePrefix("/")
                val file = if (id.isEmpty()) add(about.getString("name"), about.getJSONObject("appProperties"), bytes) else {
                    if (x.requestHeaders.getFirst("X-HTTP-Method-Override") != "PATCH" || about.has("parents")) return x.answer(400, "{}")
                    (files[id] ?: return x.answer(404, "{}")).apply { name = about.getString("name"); properties = about.getJSONObject("appProperties"); this.bytes = bytes; modified = System.currentTimeMillis() }
                }
                x.answer(200, json(file).toString())
            }
            path.startsWith("/upload/") -> {
                val about = JSONObject(x.requestBody.readBytes().toString(Charsets.UTF_8))
                val id = "s${ids.incrementAndGet()}"
                sessions[id] = Session(about.getString("name"), about.getJSONObject("appProperties"), x.requestHeaders.getFirst("X-Upload-Content-Length").toLong())
                x.responseHeaders.add("Location", "$base/session/$id")
                x.answer(200, "")
            }
            path.startsWith("/session/") -> {
                val session = sessions[path.substringAfterLast('/')] ?: return x.answer(404, "{}")
                val range = x.requestHeaders.getFirst("Content-Range")
                if (!range.startsWith("bytes */")) {
                    val from = range.removePrefix("bytes ").substringBefore('-').toInt()
                    check(from == session.held.size) { "part at $from, ${session.held.size} held" }
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = x.requestBody.read(buffer)
                        if (n < 0) break
                        session.held += buffer.copyOf(n)
                        cutAfter -= n
                        if (cutAfter <= 0) { cutAfter = Long.MAX_VALUE; throw Cut() }
                    }
                }
                if (session.held.size.toLong() == session.size) x.answer(200, json(files.values.firstOrNull { it.bytes === session.held } ?: add(session.name, session.properties, session.held)).toString())
                else { if (session.held.isNotEmpty()) x.responseHeaders.add("Range", "bytes=0-${session.held.size - 1}"); x.answer(308, "") }
            }
            else -> x.answer(404, "{}")
        }
    }

    private fun add(name: String, properties: JSONObject, bytes: ByteArray) = Entry("f${ids.incrementAndGet()}", name, properties, bytes).also { files[it.id] = it }

    private fun json(e: Entry) = JSONObject().put("id", e.id).put("name", e.name).put("appProperties", e.properties).put("size", "${e.bytes.size}")
        .put("sha256Checksum", MessageDigest.getInstance("SHA-256").digest(e.bytes).joinToString("") { "%02x".format(it) }).put("modifiedTime", Instant.ofEpochMilli(e.modified).toString())

    private fun HttpExchange.answer(code: Int, text: String) {
        val bytes = text.toByteArray()
        sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }

    override fun close() = server.stop(0)
}
