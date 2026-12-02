package no.aura.box

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import no.aura.box.ui.Brand

data class MenuEntry(val id: String, val label: String, val icon: ImageVector)

class MenuOrder(private val store: KeyValueStore, private val key: String = "menu.order") {
    private var order by mutableStateOf(store.get(key).orEmpty().split('|').filter(String::isNotEmpty).distinct())

    fun arrange(entries: List<MenuEntry>): List<MenuEntry> {
        val byId = entries.associateBy { it.id }
        return order.mapNotNull(byId::get) + entries.filter { it.id !in order }
    }

    fun move(entries: List<MenuEntry>, id: String, step: Int): Boolean {
        val current = arrange(entries).map { it.id }.toMutableList()
        val from = current.indexOf(id)
        if (from < 0 || from + step !in current.indices) return false
        current.add(from + step, current.removeAt(from))
        order = current + order.filter { it !in current }
        store.put(key, order.joinToString("|"))
        return true
    }

    fun reset() {
        order = emptyList()
        store.put(key, null)
    }
}

internal fun menuEntries(destinations: List<Destination>, plugins: List<AuraPluginPage>, homeLabel: String = Destination.Home.label) =
    destinations.map { MenuEntry(it.name, if (it == Destination.Home) homeLabel else it.label, it.icon) } +
        plugins.map { MenuEntry("plugin:${it.key}", t(it.title), it.icon) }

@Composable
fun MenuEditor(order: MenuOrder, entries: List<MenuEntry>, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t("Menu editor")) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(order.arrange(entries), key = { _, item -> item.id }) { index, item ->
                    Surface(shape = RoundedCornerShape(12.dp), color = Color.White.copy(alpha = .06f)) {
                        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(44.dp).pointerInput(item.id, entries, order) {
                                var travel = 0f
                                val threshold = 56.dp.toPx()
                                detectDragGesturesAfterLongPress(onDragStart = { travel = 0f }) { change, amount ->
                                    change.consume()
                                    travel += amount.y
                                    while (kotlin.math.abs(travel) >= threshold) {
                                        val step = if (travel > 0) 1 else -1
                                        if (!order.move(entries, item.id, step)) {
                                            travel = 0f
                                            break
                                        }
                                        travel -= step * threshold
                                    }
                                }
                            }, contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.DragHandle, t("Drag to reorder"))
                            }
                            Icon(item.icon, null, Modifier.size(19.dp))
                            Text(item.label, Modifier.weight(1f).padding(start = 8.dp), maxLines = 1)
                            IconButton({ order.move(entries, item.id, -1) }, enabled = index > 0) {
                                Icon(Icons.Rounded.ArrowUpward, t("Move up"))
                            }
                            IconButton({ order.move(entries, item.id, 1) }, enabled = index < entries.lastIndex) {
                                Icon(Icons.Rounded.ArrowDownward, t("Move down"))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(t("Close")) } },
        dismissButton = { TextButton(order::reset) { Text(t("Reset order")) } },
    )
}

@Composable
internal fun FloatingMenu(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(14.dp), color = Color(0xFF322D2A),
        border = BorderStroke(1.dp, Color.White.copy(alpha = .15f)), shadowElevation = 7.dp) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
internal fun FloatingMenuButton(icon: ImageVector, label: String, selected: Boolean = false, click: () -> Unit) {
    IconButton(click) { Icon(icon, label, Modifier.size(24.dp), tint = if (selected) Brand else Color(0xFFD4CFCC)) }
}
