package ui.sentinel

object SentinelJarvisPage {
    const val BG_OBSIDIAN = "#0B0D12"
    const val ACCENT_AMBER = "#FF7A00"

    private fun escape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

    fun renderHtml(state: SentinelDashboardState): String {
        val statusText = if (state.serviceRunning) "AKTIV" else "AV"
        val modeText = if (state.mode == SentinelMode.LIVE) "Aktivt forsvar (Live)" else "Overvåkning (Dry-Run)"
        val qosText = if (state.backupThrottled) "QoS: Backup nedskalert (strømming aktiv)" else "QoS: Normal"

        val deviceRows = state.devices.joinToString("\n") { d ->
            "<li>${escape(d.deviceId)} (${escape(d.appType)}) - ${escape(d.ipAddress)} | ${d.trustState} | Epoch ${d.keyEpoch}</li>"
        }
        val patchRows = state.recentPatches.joinToString("\n") { p ->
            "<li>${escape(p.patchId)} | applied=${p.applied} | rolledBack=${p.rolledBack} | Ed25519+ML-DSA-65=${p.signatureHex.take(12)}</li>"
        }

        return """
            <section id="sentinel-jarvis" style="background:$BG_OBSIDIAN;color:#F3F4F6;font-family:system-ui,sans-serif;padding:24px;">
              <header style="display:flex;justify-content:space-between;align-items:center;border-bottom:1px solid #1F2430;padding-bottom:16px;">
                <h1 style="margin:0;color:$ACCENT_AMBER;">Sentinel Jarvis: $statusText</h1>
                <span>Modus: $modeText</span>
              </header>
              <div style="display:grid;grid-template-columns:repeat(4,1fr);gap:12px;margin:16px 0;">
                <div>Latens: ${state.avgLatencyMs} ms</div>
                <div>Pakketap: ${state.packetLossPct}%</div>
                <div>$qosText</div>
                <div>AdGuard DNS blokkert: ${state.dnsBlocked24h}</div>
              </div>
              <h2>Tilkoblede Aura-enheter (${state.devices.size})</h2>
              <ul>$deviceRows</ul>
              <h2>Patch-logg (Ed25519 + ML-DSA-65)</h2>
              <ul>$patchRows</ul>
            </section>
        """.trimIndent()
    }
}
