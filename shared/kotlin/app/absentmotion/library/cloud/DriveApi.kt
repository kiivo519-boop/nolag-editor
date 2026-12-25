package app.absentmotion.library.cloud

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URLEncoder

class CloudFailure(val code: Int, val reason: String) : IOException("Google answered $code $reason") {
    val full: Boolean get() = reason == "storageQuotaExceeded"
    val signedOut: Boolean get() = code == 401 || reason == "invalid_grant"
    /** The owner has not turned the Drive interface on for the app's entry at Google. */
    val driveOff: Boolean get() = reason == "accessNotConfigured" || reason == "SERVICE_DISABLED"
    val lost: Boolean get() = code == 404 || code == 410
}

internal class CloudAnswer(val code: Int, private val connection: HttpURLConnection, val text: String) {
    fun header(name: String): String? = connection.getHeaderField(name)
    fun json(): JSONObject = JSONObject(text.ifBlank { "{}" })
}

internal fun cloudCall(
    method: String, url: String, headers: Map<String, String> = emptyMap(), length: Long = -1, body: ((OutputStream) -> Unit)? = null,
    accepted: Set<Int> = setOf(200, 201, 204), read: ((HttpURLConnection) -> Unit)? = null,
): CloudAnswer {
    val connection = java.net.URI(url).toURL().openConnection() as HttpURLConnection
    try {
        connection.requestMethod = method
        connection.connectTimeout = 20_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = method == "GET"
        connection.useCaches = false
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        if (method != "GET") {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(length.coerceAtLeast(0))
            connection.outputStream.use { out -> body?.invoke(out) }
        }
        val code = connection.responseCode
        if (code in accepted) {
            if (read != null) { read(connection); return CloudAnswer(code, connection, "") }
            return CloudAnswer(code, connection, runCatching { connection.inputStream }.getOrNull()?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
        }
        val text = connection.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        throw CloudFailure(code, reasonOf(text))
    } finally {
        connection.disconnect()
    }
}

private fun reasonOf(text: String): String = runCatching {
    val json = JSONObject(text)
    val error = json.optJSONObject("error") ?: return@runCatching json.optString("error")
    error.optJSONArray("errors")?.optJSONObject(0)?.optString("reason")?.takeIf { it.isNotEmpty() } ?: error.optString("status")
}.getOrDefault("")

internal fun query(vararg pairs: Pair<String, String>): String =
    pairs.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }

class DriveFile(val id: String, val name: String, val size: Long, val sha256: String, val modified: String, val properties: Map<String, String>)

class DriveAccount(val email: String, val free: Long)

class DriveApi(private val token: (renew: Boolean) -> String, private val base: String = BASE) {
    private fun headers(more: Map<String, String>, renew: Boolean) = more + ("Authorization" to "Bearer " + token(renew))

    private fun call(
        method: String, url: String, more: Map<String, String> = emptyMap(), length: Long = -1, body: ((OutputStream) -> Unit)? = null,
        accepted: Set<Int> = setOf(200, 201, 204), read: ((HttpURLConnection) -> Unit)? = null,
    ): CloudAnswer = try {
        cloudCall(method, url, headers(more, false), length, body, accepted, read)
    } catch (e: CloudFailure) {
        if (e.code != 401) throw e
        cloudCall(method, url, headers(more, true), length, body, accepted, read)
    }

    fun account(): DriveAccount {
        val json = call("GET", "$base/drive/v3/about?" + query("fields" to "user(emailAddress),storageQuota(limit,usage)")).json()
        val quota = json.optJSONObject("storageQuota")
        val limit = quota?.optString("limit")?.toLongOrNull()
        return DriveAccount(json.optJSONObject("user")?.optString("emailAddress").orEmpty(), if (limit == null) Long.MAX_VALUE else limit - (quota.optString("usage").toLongOrNull() ?: 0L))
    }

    fun list(): List<DriveFile> {
        val out = ArrayList<DriveFile>()
        var page = ""
        do {
            val asked = listOfNotNull(
                "q" to "trashed = false and appProperties has { key='sm' and value='1' }",
                "fields" to "nextPageToken,files($FIELDS)", "pageSize" to "1000", "spaces" to "drive",
                page.takeIf { it.isNotEmpty() }?.let { "pageToken" to it },
            )
            val json = call("GET", "$base/drive/v3/files?" + query(*asked.toTypedArray())).json()
            val files = json.optJSONArray("files")
            for (i in 0 until (files?.length() ?: 0)) out += file(files!!.getJSONObject(i))
            page = json.optString("nextPageToken")
        } while (page.isNotEmpty())
        return out
    }

    fun folder(name: String): String =
        call("POST", "$base/drive/v3/files?fields=id", mapOf("Content-Type" to JSON), JSONObject()
            .put("name", name).put("mimeType", "application/vnd.google-apps.folder").put("appProperties", JSONObject(mapOf("sm" to "1", "kind" to "folder")))).json().getString("id")

    private fun call(method: String, url: String, more: Map<String, String>, json: JSONObject, accepted: Set<Int> = setOf(200, 201, 204)): CloudAnswer {
        val bytes = json.toString().toByteArray()
        return call(method, url, more, bytes.size.toLong(), { it.write(bytes) }, accepted)
    }

    private fun described(name: String, properties: Map<String, String>, folder: String?) = JSONObject()
        .put("name", name).put("appProperties", JSONObject(properties + ("sm" to "1"))).also { if (folder != null) it.put("parents", org.json.JSONArray(listOf(folder))) }

    /** Creates a small file, or changes [id] in place. */
    fun put(id: String?, folder: String, name: String, properties: Map<String, String>, content: File): DriveFile {
        val mark = "part" + java.util.UUID.randomUUID().toString().replace("-", "")
        val head = ("--$mark\r\nContent-Type: $JSON\r\n\r\n" + described(name, properties, folder.takeIf { id == null }) +
            "\r\n--$mark\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray()
        val tail = "\r\n--$mark--\r\n".toByteArray()
        val more = mapOf("Content-Type" to "multipart/related; boundary=$mark") + if (id != null) mapOf("X-HTTP-Method-Override" to "PATCH") else emptyMap()
        val length = content.length()
        return file(call("POST", "$base/upload/drive/v3/files" + (if (id != null) "/$id" else "") + "?uploadType=multipart&" + query("fields" to FIELDS), more, head.size + length + tail.size, { out ->
            out.write(head)
            content.inputStream().use { it.copyExactly(out, length) }
            out.write(tail)
        }).json())
    }

    /** Asks for an address that takes the file in parts and can be continued later. */
    fun startUpload(folder: String, name: String, properties: Map<String, String>, type: String, size: Long): String =
        call("POST", "$base/upload/drive/v3/files?uploadType=resumable&" + query("fields" to FIELDS), mapOf(
            "Content-Type" to JSON, "X-Upload-Content-Type" to type, "X-Upload-Content-Length" to "$size",
        ), described(name, properties, folder)).header("Location") ?: throw IOException("Google gave no upload address")

    class Sent(val next: Long, val file: DriveFile?)

    /** How much of an upload Google already holds. */
    fun sent(session: String, size: Long): Sent = sent(cloudCall("PUT", session, mapOf("Content-Range" to "bytes */$size"), 0, null, UPLOAD), size)

    fun send(session: String, from: Long, count: Long, size: Long, body: (OutputStream) -> Unit): Sent =
        sent(cloudCall("PUT", session, mapOf("Content-Range" to "bytes $from-${from + count - 1}/$size"), count, body, UPLOAD), size)

    private fun sent(answer: CloudAnswer, size: Long): Sent =
        if (answer.code != 308) Sent(size, file(answer.json())) else Sent(answer.header("Range")?.substringAfterLast('-')?.trim()?.toLongOrNull()?.plus(1) ?: 0L, null)

    /** Adds the bytes after [out]'s present length; [step] may throw to stop. */
    fun download(id: String, out: File, step: (Long) -> Unit = {}) {
        val have = out.length()
        call("GET", "$base/drive/v3/files/$id?alt=media", if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap(), accepted = setOf(200, 206)) { connection ->
            val goesOn = connection.responseCode == 206
            java.io.FileOutputStream(out, goesOn).use { file ->
                val buffer = ByteArray(1 shl 16)
                var done = if (goesOn) have else 0L
                connection.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        file.write(buffer, 0, n)
                        done += n
                        step(done)
                    }
                }
            }
        }
    }

    private fun file(json: JSONObject): DriveFile {
        val properties = json.optJSONObject("appProperties")
        return DriveFile(json.getString("id"), json.optString("name"), json.optString("size").toLongOrNull() ?: 0L, json.optString("sha256Checksum"), json.optString("modifiedTime"),
            properties?.keys()?.asSequence()?.associateWith { properties.optString(it) }.orEmpty())
    }

    companion object {
        const val BASE = "https://www.googleapis.com"
        private const val FIELDS = "id,name,size,sha256Checksum,modifiedTime,appProperties"
        private const val JSON = "application/json; charset=UTF-8"
        private val UPLOAD = setOf(200, 201, 308)
    }
}

internal fun InputStream.copyExactly(out: OutputStream, count: Long, step: (Long) -> Unit = {}) {
    val buffer = ByteArray(1 shl 16)
    var left = count
    while (left > 0) {
        val n = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
        if (n < 0) throw IOException("The file ended early")
        out.write(buffer, 0, n)
        left -= n
        step(count - left)
    }
}

internal fun InputStream.skipExactly(count: Long) {
    var left = count
    while (left > 0) {
        val n = skip(left)
        if (n > 0) left -= n else if (read() < 0) throw IOException("The file ended early") else left--
    }
}
