package io.freefall.core

/** A node of the accessibility tree as the platform reports it (screen pixels). */
class AxNode(
    val role: String,
    val title: String? = null,
    val label: String? = null,
    val placeholder: String? = null,
    val id: String? = null,
    val value: String? = null,
    val enabled: Boolean = true,
    /** Password and other secure fields: the node and its subtree never leave the phone. */
    val secure: Boolean = false,
    val dialog: Boolean = false,
    val x: Int, val y: Int, val w: Int, val h: Int,
    val children: List<AxNode> = emptyList(),
)

/** The numbered element table, built exactly like the desktop clients' (privacy.rs element_table). */
object ElementTable {
    const val MAX_ELEMENTS = 150
    private val CONTROLS = setOf(
        "button", "field", "link", "tab", "menuitem", "cell", "row", "checkbox", "radio", "combobox", "slider", "document", "terminal",
    )
    private val CONTENT = setOf("text", "image")

    class Result(val elements: List<AxElement>, val truncated: Boolean)

    private class Found(val group: Int, val node: AxNode, val dialog: String?)

    fun build(roots: List<AxNode>, frameW: Int, frameH: Int): Result {
        val found = ArrayList<Found>()
        fun walk(n: AxNode, dialog: String?) {
            if (n.secure) return // the whole subtree
            val cx = n.x + n.w / 2
            val cy = n.y + n.h / 2
            val inside = cx >= 0 && cy >= 0 && cx < frameW && cy < frameH
            val group = when (n.role) {
                in CONTROLS -> if (n.enabled) 0 else 1
                in CONTENT -> 2
                else -> null
            }
            if (group != null && inside) found.add(Found(group, n, dialog))
            val own = if (n.dialog) (n.title ?: n.label)?.trim()?.take(200)?.takeIf { it.isNotEmpty() } else null
            val inner = own ?: dialog
            for (c in n.children) walk(c, inner)
        }
        for (r in roots) walk(r, null)
        found.sortWith(compareBy({ it.group }, { it.node.y }, { it.node.x }))
        val truncated = found.size > MAX_ELEMENTS
        val table = found.take(MAX_ELEMENTS).mapIndexed { i, f ->
            val n = f.node
            AxElement(
                n = i + 1, role = n.role, title = n.title, label = n.label, placeholder = n.placeholder, id = n.id,
                value = n.value, enabled = if (n.enabled) null else false, dialog = f.dialog,
                x = n.x, y = n.y, w = n.w, h = n.h,
            )
        }
        return Result(table, truncated)
    }
}
