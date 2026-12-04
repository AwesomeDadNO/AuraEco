package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import no.aura.box.ui.FilterButton
import no.aura.box.ui.Pill
import no.aura.box.ui.Shelf

enum class HomeRow(val label: String, val shown: Boolean = true) {
    Apps("Favorite apps"),
    Continue("Continue watching"),
    Watchlist("My List", false),
    Trending("Trending"),
    Movies("Trending movies"),
    Series("Trending series"),
    New("New"),
    Family("Family", false),
    Animation("Animation", false),
    Music("AuraAmp"),
}

class HomeLayout(private val store: KeyValueStore) {
    private var order by mutableStateOf(readIds(store, "home.rowOrder"))
    private var enabled by mutableStateOf(readIds(store, "home.rowsEnabled").toSet())
    private var disabled by mutableStateOf(readIds(store, "home.rowsDisabled").toSet())

    fun arranged(available: List<HomeRow>): List<HomeRow> {
        val ids = order + available.map { it.name }
        val rows = available.associateBy { it.name }
        return ids.distinct().mapNotNull(rows::get)
    }

    fun isShown(row: HomeRow, default: Boolean = row.shown): Boolean = when (row.name) {
        in disabled -> false
        in enabled -> true
        else -> default
    }

    fun move(row: HomeRow, by: Int, available: List<HomeRow>) {
        val arranged = arranged(available).toMutableList()
        val from = arranged.indexOf(row)
        val to = from + by
        if (from == -1 || to !in arranged.indices) return
        arranged.removeAt(from)
        arranged.add(to, row)
        order = arranged.map { it.name } + order.filterNot { id -> arranged.any { it.name == id } }
        writeIds(store, "home.rowOrder", order)
    }

    fun toggle(row: HomeRow, default: Boolean) {
        val show = !isShown(row, default)
        enabled = if (show) enabled + row.name else enabled - row.name
        disabled = if (show) disabled - row.name else disabled + row.name
        writeIds(store, "home.rowsEnabled", enabled)
        writeIds(store, "home.rowsDisabled", disabled)
    }
}

@Composable
fun HomeLayoutEditor(
    layout: HomeLayout, rows: List<HomeRow>, default: (HomeRow) -> Boolean = { it.shown },
    onReorder: () -> Unit = {}, close: () -> Unit,
) {
    val arranged = layout.arranged(rows)
    AlertDialog(onDismissRequest = close, title = { Text(t("Customize Home")) }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(arranged, key = { it.name }) { row ->
                val index = arranged.indexOf(row)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(t(row.label))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val shown = layout.isShown(row, default(row))
                        FilterButton(t(if (shown) "Shown" else "Hidden"), shown) { layout.toggle(row, default(row)) }
                        if (index > 0) Pill(t("Up")) { layout.move(row, -1, rows); onReorder() }
                        if (index < arranged.lastIndex) Pill(t("Down")) { layout.move(row, 1, rows); onReorder() }
                    }
                }
            }
        }
    }, confirmButton = { Pill(t("Close"), onClick = close) })
}

private fun readIds(store: KeyValueStore, key: String): List<String> =
    store.get(key).orEmpty().lineSequence().filter(String::isNotBlank).distinct().toList()

private fun writeIds(store: KeyValueStore, key: String, ids: Collection<String>) =
    store.put(key, ids.joinToString("\n"))

const val ApprovedHomeAppsKey = "home.approvedApps"

internal class HomeFavorites(private val store: KeyValueStore) {
    var ids by mutableStateOf(readIds(store, "home.favoriteApps"))
        private set

    fun save(updated: List<String>) {
        ids = updated
        writeIds(store, "home.favoriteApps", ids)
    }
}

internal fun AppCatalog.approvedHomeApps(store: KeyValueStore): AppCatalog =
    object : AppCatalog {
        override suspend fun list() = this@approvedHomeApps.list().filter { it.id in readIds(store, ApprovedHomeAppsKey) }
        override fun launch(id: String) = id in readIds(store, ApprovedHomeAppsKey) && this@approvedHomeApps.launch(id)
    }

@Composable
internal fun HomeAppsRow(catalog: AppCatalog, favorites: HomeFavorites, edit: () -> Unit) {
    val installed by produceState(emptyList<AppEntry>(), catalog) { value = catalog.list() }
    var failed by remember { mutableStateOf(false) }
    Shelf(t("Favorite apps")) {
        items(favorites.ids.mapNotNull { id -> installed.firstOrNull { it.id == id } }, key = { it.id }) { app ->
            val logo = app.icon?.let { androidx.compose.ui.graphics.painter.BitmapPainter(it) }
            Pill(app.label, logo = logo) { failed = !catalog.launch(app.id) }
        }
        item { Pill(t("Edit"), onClick = edit) }
    }
    if (failed) Text(t("Could not open the app."))
}

@Composable
fun HomeAppPicker(catalog: AppCatalog, selected: List<String>, label: String, save: (List<String>) -> Unit, close: () -> Unit) {
    val installed by produceState<List<AppEntry>?>(null, catalog) { value = catalog.list() }
    var choices by remember(catalog, selected) { mutableStateOf(selected) }
    AlertDialog(onDismissRequest = close, title = { Text(t(label)) }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp).widthIn(min = 210.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (installed == null) item { Text(t("Loading …")) }
            else if (installed.isNullOrEmpty()) item { Text(t("No apps available.")) }
            val apps = installed.orEmpty().sortedBy { choices.indexOf(it.id).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
            items(apps, key = { it.id }) { app ->
                val index = choices.indexOf(app.id)
                Column(Modifier.fillMaxWidth()) {
                    FilterButton(app.label, index >= 0) {
                        choices = if (index >= 0) choices - app.id else choices + app.id
                    }
                    if (index >= 0) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        fun move(to: Int) {
                            choices = choices.toMutableList().apply { add(to, removeAt(index)) }
                        }
                        if (index > 0) Pill(t("Up")) { move(index - 1) }
                        if (index < choices.lastIndex) Pill(t("Down")) { move(index + 1) }
                    }
                }
            }
        }
    }, confirmButton = { Pill(t("Save")) { save(choices); close() } },
        dismissButton = { Pill(t("Cancel"), onClick = close) })
}

@Composable
internal fun HomeSettingsButtons(
    layout: HomeLayout, rows: List<HomeRow>, apps: AppCatalog?, favorites: HomeFavorites, approvalStore: KeyValueStore? = null,
) {
    var editor by remember { mutableStateOf(false) }
    var favoritesEditor by remember { mutableStateOf(false) }
    var approvalEditor by remember { mutableStateOf(false) }
    Pill(t("Customize Home")) { editor = true }
    if (apps != null) {
        Pill(t("Favorite apps")) { favoritesEditor = true }
        if (approvalStore != null) Pill(t("Approved apps for children")) { approvalEditor = true }
        if (favoritesEditor) HomeAppPicker(apps, favorites.ids, "Favorite apps", favorites::save) { favoritesEditor = false }
        if (approvalEditor && approvalStore != null) HomeAppPicker(apps, readIds(approvalStore, ApprovedHomeAppsKey),
            "Approved apps for children", { writeIds(approvalStore, ApprovedHomeAppsKey, it) }) { approvalEditor = false }
    }
    if (editor) HomeLayoutEditor(layout, rows) { editor = false }
}

internal fun sharedHomeRows(platform: AuraPlatform, music: Boolean, restricted: Boolean = false) = buildList {
    if (platform.homeApps != null) add(HomeRow.Apps)
    if (music && !restricted) add(HomeRow.Music)
    if (!restricted) add(HomeRow.Trending)
    if (!restricted && platform.device != Device.DESKTOP) add(HomeRow.Continue)
    add(HomeRow.Movies)
    add(HomeRow.Series)
    add(HomeRow.Family)
    add(HomeRow.Animation)
}
