package no.aura.home

object AuraHomeUi {
    const val BG_OBSIDIAN = "#0B0D12"
    const val ACCENT_AMBER = "#FF7A00"

    fun renderHtml(devices: List<HomeDevice>, cinemaModeActive: Boolean): String {
        val rooms = devices.groupBy { it.room }
        val roomHtml = rooms.entries.joinToString("\n") { (room, devs) ->
            val items = devs.joinToString("") { d ->
                "<li>${d.name} (${d.kind}) · ${if (d.kind == DeviceKind.DOOR_LOCK) (if (d.locked) "LÅST" else "ULÅST") else "${d.level}%"}</li>"
            }
            "<div><h3>$room</h3><ul>$items</ul></div>"
        }
        return """
            <section id="aura-home" style="background:$BG_OBSIDIAN;color:#F3F4F6;font-family:system-ui,sans-serif;padding:24px;">
              <header style="display:flex;justify-content:space-between;align-items:center;border-bottom:1px solid #1F2430;padding-bottom:12px;">
                <h1 style="margin:0;color:$ACCENT_AMBER;">AuraHome</h1>
                <button data-scene="cinema_mode" style="background:$ACCENT_AMBER;color:#0B0D12;border:none;padding:8px 14px;border-radius:8px;">
                  Kinomodus: ${if (cinemaModeActive) "AKTIV" else "AV"}
                </button>
              </header>
              $roomHtml
            </section>
        """.trimIndent()
    }
}
