package no.aura.box.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.box.Catalog
import no.aura.box.KeyValueStore
import no.aura.box.t
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbTitle

class MyServices(private val store: KeyValueStore, private val prefix: String = "watch.services") {
    var selected by mutableStateOf(store.get(prefix).orEmpty().split(',').mapNotNull(String::toIntOrNull).toSet())
        private set
    var rentAndBuy by mutableStateOf(store.get("$prefix.rent") == "true")
        private set
    var enabled by mutableStateOf(false)
        private set
    var editing by mutableStateOf(false)
        private set

    fun toggle() {
        if (selected.isEmpty()) editing = true else enabled = !enabled
    }

    fun edit() { editing = true }
    fun cancel() { editing = false }

    fun save(ids: Set<Int>, paid: Boolean) {
        store.put(prefix, ids.sorted().joinToString(","))
        store.put("$prefix.rent", paid.toString())
        selected = ids
        rentAndBuy = paid
        enabled = ids.isNotEmpty()
        editing = false
    }
}

class ServiceMatches<T> internal constructor(private val matches: Set<TitleRef>?, val loading: Boolean, private val ref: (T) -> TitleRef) {
    fun filter(items: List<T>): List<T> =
        if (matches == null && !loading) items else items.filter { ref(it) in matches.orEmpty() }
}

@Composable
fun rememberServiceMatches(options: MyServices?, items: List<TmdbTitle>): ServiceMatches<TmdbTitle> =
    rememberServiceMatches(options, items, TmdbTitle::ref)

@Composable
fun <T> rememberServiceMatches(options: MyServices?, items: List<T>, ref: (T) -> TitleRef): ServiceMatches<T> {
    val enabled = options?.enabled == true
    val ids = options?.selected.orEmpty()
    val paid = options?.rentAndBuy == true
    val refs = if (enabled) items.map(ref).distinct().take(120) else emptyList()
    var found by remember(enabled, refs, ids, paid) { mutableStateOf<Set<TitleRef>?>(null) }
    LaunchedEffect(enabled, refs, ids, paid) {
        if (enabled) found = coroutineScope {
            val workers = Semaphore(4)
            refs.map { ref ->
                async {
                    val providers = workers.withPermit { Catalog.availability(ref, "NO") }?.providers.orEmpty()
                    ref.takeIf { providers.any { it.id in ids && (it.included || paid && it.rentOrBuy) } }
                }
            }.mapNotNull { it.await() }.toSet()
        }
    }
    return ServiceMatches(found.takeIf { enabled }, enabled && found == null, ref)
}

@Composable
fun MyServicesControls(options: MyServices, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterButton(t("My services"), selected = options.enabled, onClick = options::toggle)
        Pill(t("Edit services"), Icons.Outlined.Settings, onClick = options::edit)
    }
    if (options.editing) {
        val choices by produceState<Map<Int, String>?>(null) { value = Catalog.watchServices("NO") }
        var ids by remember(options) { mutableStateOf(options.selected) }
        var paid by remember(options) { mutableStateOf(options.rentAndBuy) }
        AlertDialog(
            onDismissRequest = options::cancel,
            title = { Text(t("My services")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val services = choices
                    when {
                        services == null -> CircularProgressIndicator(Modifier.size(24.dp))
                        services.isEmpty() -> Text(t("Could not load streaming services."))
                        else -> LazyColumn(Modifier.heightIn(max = 280.dp)) {
                            items(services.entries.sortedBy { it.value.lowercase() }, key = { it.key }) { (id, name) ->
                                androidx.compose.material3.TextButton(
                                    onClick = { ids = if (id in ids) ids - id else ids + id },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(if (id in ids) "✓ $name" else name, Modifier.weight(1f)) }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(paid, { paid = it })
                        Text(t("Include rent and buy"))
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton({ options.save(ids, paid) }) { Text(t("Save")) } },
            dismissButton = { androidx.compose.material3.TextButton(options::cancel) { Text(t("Cancel")) } },
        )
    }
}

fun serviceTitleRef(type: String, id: Int): TitleRef =
    TitleRef(if (type == "tv") MediaType.TV else MediaType.MOVIE, id)
