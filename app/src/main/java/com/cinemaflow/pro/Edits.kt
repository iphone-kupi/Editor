package com.cinemaflow.pro

const val MIN_CLIP_MS = 100L

fun Project.update(id: String, change: (Clip) -> Clip) =
    copy(clips = clips.map { if (it.id == id) change(it) else it })

fun Project.remove(id: String) = copy(clips = clips.filterNot { it.id == id })

fun Project.move(id: String, by: Int): Project {
    val from = clips.indexOfFirst { it.id == id }
    val to = from + by
    if (from < 0 || to !in clips.indices) return this
    return copy(clips = clips.toMutableList().apply { add(to, removeAt(from)) })
}

private fun Clip.canCut(at: Long) = at - inMs >= MIN_CLIP_MS && outMs - at >= MIN_CLIP_MS

/** [at] is a position in the source file, in ms. */
fun Project.split(id: String, at: Long): Project {
    val i = clips.indexOfFirst { it.id == id }
    val c = clips.getOrNull(i) ?: return this
    if (!c.canCut(at)) return this
    val right = c.copy(inMs = at, id = java.util.UUID.randomUUID().toString())
    return copy(clips = clips.toMutableList().apply {
        set(i, c.copy(outMs = at))
        add(i + 1, right)
    })
}

fun Project.trimStart(id: String, at: Long) = update(id) { if (it.canCut(at)) it.copy(inMs = at) else it }

fun Project.trimEnd(id: String, at: Long) = update(id) { if (it.canCut(at)) it.copy(outMs = at) else it }

class History(initial: Project) {
    private val past = ArrayDeque<Project>()
    private val future = ArrayDeque<Project>()
    var current = initial
        private set

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun push(next: Project) {
        if (next == current) return
        past.addLast(current)
        if (past.size > 100) past.removeFirst()
        future.clear()
        current = next
    }

    fun undo() {
        val previous = past.removeLastOrNull() ?: return
        future.addLast(current)
        current = previous
    }

    fun redo() {
        val next = future.removeLastOrNull() ?: return
        past.addLast(current)
        current = next
    }
}
