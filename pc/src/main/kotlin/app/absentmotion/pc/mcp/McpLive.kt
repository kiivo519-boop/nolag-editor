package app.absentmotion.pc.mcp

import android.content.Context
import app.absentmotion.editor.EditorState
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.Scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Changes by an AI app to the project that is open in the window. The app's own process passes them on through a socket file in
 * the app's data folder, which no network can reach, and the window makes them as steps of its undo history: they show at once
 * and Ctrl+Z takes them back. The file exists only while the switch is on and a project is open.
 */
object McpLive {
    private const val SAVE = "_save"
    private const val LINE = 4 shl 20
    /** Drawn from the saved project by the AI app's own process, so the window's preview is left alone. */
    private val drawn = setOf("render_frame", "export_video")

    @Volatile private var editor: EditorState? = null
    private var server: ServerSocketChannel? = null
    private var tools: List<Tool> = emptyList()

    private fun file(data: File): Path = data.resolve("ai.sock").toPath()

    /** Called by the window whenever another project is open, and by the switch. */
    @Synchronized fun follow(open: EditorState?, context: Context, on: Boolean = McpSwitch.enabled(), data: File = android.content.Desk.dataDir) {
        editor = open
        if (on && open != null && !open.lookOnly) start(open, context, data) else stop(data)
    }

    @Synchronized fun switched(on: Boolean, context: Context) = follow(editor, context, on)

    private fun start(open: EditorState, context: Context, data: File) {
        if (server?.isOpen == true) return
        val place = file(data)
        val made = try {
            data.mkdirs()
            java.nio.file.Files.deleteIfExists(place)
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).also { it.bind(UnixDomainSocketAddress.of(place)) }
        } catch (e: Exception) {
            System.err.println("mcp live: $e")
            return
        }
        runCatching { place.toFile().run { setReadable(false, false); setReadable(true, true); setWritable(false, false); setWritable(true, true) } }
        tools = McpTools(Window(context, open.store)).all
        server = made
        Thread({
            while (made.isOpen) {
                val client = runCatching { made.accept() }.getOrNull() ?: break
                runCatching { client.use { answer(it, data) } }.onFailure { System.err.println("mcp live: $it") }
            }
        }, "am-ai").apply { isDaemon = true }.start()
    }

    private fun stop(data: File) {
        val running = server ?: return
        server = null
        runCatching { running.close() }
        runCatching { java.nio.file.Files.deleteIfExists(file(data)) }
    }

    private fun answer(client: SocketChannel, data: File) {
        val request = JSONObject(line(client) ?: return)
        val reply = try {
            if (!McpSwitch.enabled(data)) throw ToolError(McpServer.OFF)
            val name = request.getString("tool")
            val arguments = request.getJSONObject("arguments")
            if (name == SAVE) {
                val state = open(arguments.getString("project"))
                runBlocking(Dispatchers.Main) { state.endGesture(); state.saver.flush() }.get(20, TimeUnit.SECONDS)
                JSONObject().put("content", JSONArray())
            } else {
                val tool = tools.firstOrNull { it.name == name && name !in drawn } ?: throw ToolError("Unknown tool: $name")
                McpServer.check(tool.schema, arguments, "")
                JSONObject().put("content", tool.run(arguments, Call(0, null) {}))
            }
        } catch (e: ToolError) {
            JSONObject().put("error", e.message.orEmpty())
        } catch (e: Throwable) {
            System.err.println("mcp live: $e")
            JSONObject().put("error", "The tool failed: ${e.message ?: e.javaClass.simpleName}")
        }
        write(client, reply)
    }

    /** Asks the window. Null when it does not listen: then only reading the saved project is left. */
    fun ask(tool: String, arguments: JSONObject, data: File = android.content.Desk.dataDir): JSONArray? {
        val reply = try {
            SocketChannel.open(UnixDomainSocketAddress.of(file(data))).use { socket ->
                write(socket, JSONObject().put("tool", tool).put("arguments", arguments))
                JSONObject(line(socket) ?: return null)
            }
        } catch (e: java.io.IOException) {
            return null
        } catch (e: UnsupportedOperationException) {
            return null
        }
        reply.optString("error").takeIf { reply.has("error") }?.let { throw ToolError(it) }
        return reply.getJSONArray("content")
    }

    /** Runs a tool for a project that may be open in the window. */
    fun run(tool: Tool, arguments: JSONObject, call: Call, data: File = android.content.Desk.dataDir): JSONArray {
        val project = arguments.opt("project") as? String
        if (project == null || !McpLocks.openElsewhere(project, data)) return tool.run(arguments, call)
        if (tool.name in drawn) {
            ask(SAVE, JSONObject().put("project", project), data)
            return tool.run(arguments, call)
        }
        return ask(tool.name, arguments, data) ?: tool.run(arguments, call)
    }

    private fun write(socket: SocketChannel, message: JSONObject) {
        val bytes = ByteBuffer.wrap((message.toString() + "\n").toByteArray(Charsets.UTF_8))
        while (bytes.hasRemaining()) socket.write(bytes)
    }

    private fun line(socket: SocketChannel): String? {
        val input = Channels.newInputStream(socket).buffered()
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) return out.takeIf { it.size() > 0 }?.toString(Charsets.UTF_8)
            if (out.size() >= LINE) throw ToolError("The message is longer than 4 MB.")
            out.write(b)
        }
    }

    private fun open(id: String): EditorState = editor?.takeIf { it.projectId == id && !it.lookOnly } ?: throw ToolError("The project was closed just now. Try again.")

    private class Window(context: Context, store: ProjectStore) : McpProjects(context, store, thumbnails = false) {
        /** The project after each of the AI app's own steps, the newest last. Any other change in between ends the row. */
        private val mine = ArrayDeque<Scene>()

        override fun scene(id: String): Scene = open(check(id)).let { state -> runBlocking(Dispatchers.Main) { state.project } }

        override fun assertClosed(id: String) { open(id) }

        @Synchronized override fun edit(id: String, change: (Scene) -> Scene): Scene {
            val state = open(check(id))
            keep(id, scene(id))
            return runBlocking(Dispatchers.Main) {
                val before = state.project
                var wanted = before
                state.editFromOutside { scene -> change(scene).also { wanted = it } }
                if (wanted.node !== before.node && state.project.node === before.node) throw ToolError("That layer is locked. The person can unlock it in the editor.")
                if (state.project.node !== before.node) {
                    if (mine.lastOrNull()?.node !== before.node) mine.clear()
                    mine.addLast(state.project)
                }
                state.project
            }
        }

        @Synchronized override fun undo(id: String): Int {
            val state = open(check(id))
            return runBlocking(Dispatchers.Main) {
                if (mine.lastOrNull()?.node !== state.project.node || !state.canUndo) throw ToolError("The last change is not yours to undo. The person can undo it in the window with Ctrl+Z.")
                state.undo()
                mine.removeLast()
                mine.size
            }
        }
    }
}
