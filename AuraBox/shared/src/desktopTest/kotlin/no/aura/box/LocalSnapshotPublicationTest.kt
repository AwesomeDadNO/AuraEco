package no.aura.box.jvm

import kotlinx.coroutines.runBlocking
import no.aura.connect.handoff.InMemoryHandoffDeviceBus
import no.aura.connect.handoff.InMemoryLocalHandoffProvider
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.modules.sync.AuraSyncModule
import kotlin.test.*

class LocalSnapshotPublicationTest {
    @Test fun publishingOurOwnStateDoesNotReimportPairingOrReenterDeviceRefresh() = runBlocking {
        val handoff = InMemoryLocalHandoffProvider("no.aura.box", "AuraBox", InMemoryHandoffDeviceBus())
        var imported = 0
        val module = AuraSyncModule(handoffProvider = handoff, onSnapshotApplied = { imported++ })
        val local = AuraSnapshot(snapshotId="local",createdAt=100,sourceApp="AuraBox",sourceDeviceId="tv",core=no.aura.connect.model.CoreBundle(activeProfileId="main",profiles=emptyList()))
        module.applySnapshotLocally(local, publishToHandoff=true, notifyApplied=false)
        assertNotNull(module.snapshot.value)
        assertEquals("local", handoff.importFromApp("no.aura.box").getOrThrow().snapshotId)
        assertEquals(0, imported, "Local publication must not reimport its own trusted peers")
        val remote = local.copy(snapshotId="remote",createdAt=200,sourceDeviceId="phone")
        module.applySnapshotLocally(remote)
        assertEquals(1, imported, "Actual imports must still apply profiles and pairing")
    }
}
