package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Persists the user's custom top-bar widget selection and ordering in `<dataDir>/top-widgets.json`.
 */
class DesktopTopWidgetStore(
    private val file: File = File(DesktopStorage.dataDir, "top-widgets.json"),
) : TopWidgetStore {
    private val _widgets = MutableStateFlow(loadFromDisk())
    override val widgets: StateFlow<List<TopWidgetType>> = _widgets.asStateFlow()

    override fun addWidget(type: TopWidgetType) {
        if (type in _widgets.value) return
        _widgets.value = _widgets.value + type
        saveToDisk()
    }

    override fun removeWidget(type: TopWidgetType) {
        if (_widgets.value.size <= 1) return
        _widgets.value = _widgets.value.filterNot { it == type }
        saveToDisk()
    }

    override fun moveWidget(type: TopWidgetType, delta: Int) {
        val list = _widgets.value.toMutableList()
        val idx = list.indexOf(type)
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return
        list.removeAt(idx)
        list.add(target, type)
        _widgets.value = list
        saveToDisk()
    }

    override fun resetDefaults() {
        _widgets.value = defaultTopWidgets()
        saveToDisk()
    }

    private fun loadFromDisk(): List<TopWidgetType> {
        if (!file.isFile) return defaultTopWidgets()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val parsed = (0 until arr.length()).mapNotNull { idx ->
                val name = arr.optString(idx)
                TopWidgetType.entries.firstOrNull { it.name == name || it.id == name }
            }.distinct()
            parsed.ifEmpty { defaultTopWidgets() }
        }.getOrDefault(defaultTopWidgets())
    }

    private fun saveToDisk() {
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            _widgets.value.forEach { arr.put(it.name) }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString(2), Charsets.UTF_8)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
