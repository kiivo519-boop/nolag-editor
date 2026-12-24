package app.absentmotion.editor

import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.addEffect
import app.absentmotion.model.effects
import app.absentmotion.model.trimmedTo

/** Every color setting in one effect, see tools/fork_effects/build.py. */
internal const val GradeEffect = "absent.grade"
private const val BackdropEffect = "absent.backdrop"
private const val GradesAll = "gradesAll"
private val Pictureless = setOf("audio", "nullobj", "camera", "light")

/** This layer has no picture of its own: it corrects the colors of everything below it. */
internal val Layer.gradesAll: Boolean get() = node[GradesAll] == "true"

private val Layer.gradeIndex: Int get() = effects.indexOfLast { it["id"] == GradeEffect && it["hidden"] != "true" }

/** Opens the color correction of the chosen element, putting one on it first when it has none. */
fun EditorState.gradeSelected() {
    val id = selectedId ?: return
    playing = false
    if (scene.layer(id)?.gradeIndex == -1) {
        val grade = engine.effects.value.find(GradeEffect) ?: return
        editSelected { it.addEffect(grade.instance()) }
    }
    showGrade(id)
}

/** Opens the color correction of the whole edit, making it first when there is none. */
fun EditorState.gradeAll() {
    playing = false
    addOpen = false
    val old = scene.layers.lastOrNull { it.gradesAll }
    if (old != null) {
        if (old.gradeIndex == -1) {
            val grade = engine.effects.value.find(GradeEffect) ?: return
            edit { s -> s.update(old.id) { it.addEffect(grade.instance()) } }
        }
        selectedId = old.id
        return showGrade(old.id)
    }
    val grade = engine.effects.value.find(GradeEffect) ?: return
    val backdrop = engine.effects.value.find(BackdropEffect) ?: return
    val whole = backdrop.instance().let { made -> made.copy(children = made.children.map { if (it["name"] == "mask") it.with("value", "false") else it }) }
    val layer = Layer(XmlNode("shape", linkedMapOf(
        "id" to "${scene.freeLayerId()}", "label" to AppText.get(R.string.grade_title), "startTime" to "0",
        "endTime" to "${scene.pictureEnd(null).takeIf { it > 0 } ?: scene.endTimeFor(0, settings.defaultLayerDuration * 1000)}",
        "fillType" to "color", "s" to ".rect", GradesAll to "true",
    ), listOf(XmlNode("fillColor", mapOf("value" to "#ffffffff")))))
        .withTransform("location", scene.width / 2f, scene.height / 2f, 0f)
        .withProp("size", "vec2", scene.width / 2f, scene.height / 2f)
        .addEffect(whole).addEffect(grade.instance())
    edit { it.add(layer) }
    selectedId = layer.id
    showGrade(layer.id)
}

private fun EditorState.showGrade(id: Long) {
    if (selectedId != id) return
    val at = scene.layer(id)?.gradeIndex?.takeIf { it >= 0 } ?: return
    volumeOpen = false
    easingOpen = false
    panel = EditorPanel.Effects
    effectIndex = at
}

private fun Scene.pictureEnd(except: Long?): Int = layers.filter { it.id != except && !it.gradesAll }.maxOfOrNull { it.endTime } ?: 0

private fun Scene.above(id: Long): List<Layer> = layers.dropWhile { it.id != id }.drop(1).filter { it.kind !in Pictureless }

/**
 * Keeps a correction of the whole edit over the whole edit: it stays above rows that were just added, and grows and shrinks with
 * the edit. One that was moved or cut by hand is left as it is.
 */
internal fun Scene.withGradesFollowing(before: Scene): Scene {
    var next = this
    for (grade in layers) {
        if (!grade.gradesAll) continue
        val was = before.layer(grade.id) ?: continue
        if (was.startTime == grade.startTime && was.endTime == grade.endTime && was.endTime == before.pictureEnd(was.id)) {
            val end = next.pictureEnd(grade.id)
            if (end > grade.startTime && end != grade.endTime) next = next.update(grade.id) { it.trimmedTo(it.startTime, end) }
        }
        if (before.above(grade.id).isEmpty() && next.above(grade.id).any { before.layer(it.id) == null }) {
            val list = next.layers
            next = next.withLayers(list.filter { it.id != grade.id } + list.first { it.id == grade.id })
        }
    }
    return next
}
