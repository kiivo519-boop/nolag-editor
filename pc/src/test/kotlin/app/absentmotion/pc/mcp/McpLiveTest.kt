package app.absentmotion.pc.mcp

import android.content.Desk
import app.absentmotion.editor.EditorState
import app.absentmotion.engine.EngineThread
import app.absentmotion.library.AppSettings
import app.absentmotion.library.ProjectSaver
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.Recovery
import app.absentmotion.model.Scene
import app.absentmotion.model.effects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/** The AI app changes the project that is open in the window. */
class McpLiveTest {
    private fun JSONArray?.data() = JSONObject(checkNotNull(this) { "the window does not listen" }.getJSONObject(0).getString("text"))

    @Test fun changesShowInTheOpenEditorAndUndoTakesThemBack() {
        val before = System.getProperty("am.data")
        val data = createTempDirectory("mcp-live").toFile()
        System.setProperty("am.data", data.path)
        data.resolve("prefs").mkdirs()
        val switch = data.resolve("prefs/settings.properties").also { it.writeText("mcpEnabled=true\n") }
        val context = Desk.context
        val store = ProjectStore(context)
        val id = store.create(Scene.create("Live", 400, 400, 30, 0xFF000000.toInt()))
        val engine = EngineThread(0xff000000.toInt(), context)
        try {
            val state = runBlocking(Dispatchers.Main) {
                EditorState(id, store.load(id)!!, store, engine, AppSettings(context), ProjectSaver(id, store, Recovery(File(data, "recovery")), {}))
            }
            fun <T> ui(block: () -> T): T = runBlocking(Dispatchers.Main) { block() }
            assertNull(McpLive.ask("get_project", JSONObject().put("project", id), data))
            McpLive.follow(state, context, true, data)
            assertTrue(File(data, "ai.sock").exists())

            val layer = McpLive.ask("add_layer", JSONObject().put("project", id).put("kind", "text").put("text", "From the AI").put("end", 3000), data).data().getJSONArray("layers").getLong(0)
            assertEquals(listOf(layer), ui { state.project.layers.map { it.id } })
            assertTrue(ui { state.canUndo })
            assertEquals(1, store.versions.list(id).size)
            assertFalse(store.versions.list(id).single().file.readText().contains("From the AI"))
            McpLive.ask("add_effect", JSONObject().put("project", id).put("layer", layer).put("effect", "schizomax"), data).data()
            assertEquals(1, McpLive.ask("get_layer", JSONObject().put("project", id).put("layer", layer), data).data().getJSONArray("effects").length())

            // Its own two steps can be taken back, not what the person did.
            assertEquals(1, McpLive.ask("undo", JSONObject().put("project", id), data).data().getInt("left"))
            assertEquals(0, ui { state.project.layer(layer)!!.effects.size })
            ui { state.edit { it.update(layer) { l -> l.withLabel("Mine") } } }
            assertTrue(runCatching { McpLive.ask("undo", JSONObject().put("project", id), data) }.exceptionOrNull() is ToolError)
            ui { state.undo() }
            ui { state.undo() }
            assertEquals(0, ui { state.project.layers.size })

            // A locked layer stays as it is, and what the person sees is what is saved for the pictures.
            val locked = McpLive.ask("add_layer", JSONObject().put("project", id).put("kind", "null"), data).data().getJSONArray("layers").getLong(0)
            ui { state.edit { it.update(locked) { l -> l.copy(node = l.node.with("lock", "all")) } } }
            if (ui { state.project.layer(locked)!!.locked }) assertTrue(runCatching { McpLive.ask("set_layer", JSONObject().put("project", id).put("layer", locked).put("name", "x"), data) }.exceptionOrNull() is ToolError)
            assertEquals(0, McpLive.ask("_save", JSONObject().put("project", id), data)!!.length())
            assertEquals(listOf(locked), store.load(id)!!.layers.map { it.id })

            assertTrue(runCatching { McpLive.ask("export_video", JSONObject().put("project", id), data) }.exceptionOrNull() is ToolError)
            assertTrue(runCatching { McpLive.ask("get_project", JSONObject().put("project", "p999"), data) }.exceptionOrNull() is ToolError)
            switch.writeText("mcpEnabled=false\n")
            assertEquals(McpServer.OFF, runCatching { McpLive.ask("get_project", JSONObject().put("project", id), data) }.exceptionOrNull()?.message)
            McpLive.follow(state, context, false, data)
            assertFalse(File(data, "ai.sock").exists())
            assertNull(McpLive.ask("get_project", JSONObject().put("project", id), data))
        } finally {
            McpLive.follow(null, context, false, data)
            engine.close()
            if (before == null) System.clearProperty("am.data") else System.setProperty("am.data", before)
            data.deleteRecursively()
        }
    }
}
