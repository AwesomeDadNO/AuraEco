package no.aura.box.jvm

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import no.aura.box.t
import no.aura.plugins.iptv.IptvRepository

@Composable
internal fun SharedIptvPage(title: String, prefs: JvmPrefs, entry: Modifier, onSettings: (() -> Unit)?,
                            play: (String, String) -> Unit) {
    val repository = remember(prefs) { IptvRepository() }
    val scope = rememberCoroutineScope()
    val configured = repository.isConfigured(prefs)
    var category by remember(prefs) { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, configured) {
        if (configured) repository.reload(prefs, this).join()
    }

    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t(title), fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (configured) OutlinedButton({ repository.reload(prefs, scope) }, entry) { Text(t("Refresh")) }
            if (onSettings != null) OutlinedButton(onSettings, if (configured) Modifier else entry) { Text(t("Settings")) }
        }
        when {
            !configured -> Text(t("Add a playlist or TV tuner in the IPTV plugin settings."))
            repository.isLoading -> CircularProgressIndicator()
            repository.lastError != null -> Text(t(repository.lastError.orEmpty()))
            repository.channels.isEmpty() -> Text(t("No channels found."))
        }
        if (repository.categories.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(category == null, { category = null }, { Text(t("All")) }) }
                items(repository.categories.drop(1)) { group ->
                    FilterChip(category == group, { category = group }, { Text(group) })
                }
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(repository.channels.filter { category == null || it.channel.group == category }) { item ->
                val channel = item.channel
                Card(onClick = { play(channel.streamUrl, channel.name) }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        channel.logoUrl?.let { AsyncImage(it, null, Modifier.size(47.dp), contentScale = ContentScale.Fit) }
                        Column {
                            Text(channel.name, fontWeight = FontWeight.SemiBold)
                            item.currentProgram?.let { Text(it.title) }
                            item.nextProgram?.let { Text(t("Next") + " · " + it.title) }
                        }
                    }
                }
            }
        }
    }
}
