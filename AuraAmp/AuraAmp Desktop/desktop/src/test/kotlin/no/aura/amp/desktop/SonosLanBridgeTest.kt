package no.aura.amp.desktop

import no.aura.amp.desktop.core.SonosLanBridge
import no.aura.amp.desktop.core.SonosSpeaker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SonosLanBridgeTest {

    @Test
    fun soapEnvelopeFormatting() {
        val args = "<InstanceID>0</InstanceID><Speed>1</Speed>"
        val env = SonosLanBridge.buildSoapEnvelope("AVTransport", "Play", args)
        assertTrue(env.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>"))
        assertTrue(env.contains("<s:Envelope"))
        assertTrue(env.contains("<u:Play xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"))
        assertTrue(env.contains(args))
        assertTrue(env.contains("</u:Play>"))
    }

    @Test
    fun setAVTransportUriFormatting() {
        val uri = "http://192.168.1.100:8989/api/v1/amp/sonos/stream.mp3"
        val args = SonosLanBridge.buildSetAVTransportUriArgs(uri, "Take On Me")
        assertTrue(args.contains("<InstanceID>0</InstanceID>"))
        assertTrue(args.contains("<CurrentURI>$uri</CurrentURI>"))
        assertTrue(args.contains("Take On Me"))
        assertTrue(args.contains("<CurrentURIMetaData>&lt;DIDL-Lite"))
    }

    @Test
    fun playPauseStopArgsFormatting() {
        val play = SonosLanBridge.buildPlayArgs("1")
        assertEquals("<InstanceID>0</InstanceID><Speed>1</Speed>", play)

        val pause = SonosLanBridge.buildPauseArgs()
        assertEquals("<InstanceID>0</InstanceID>", pause)

        val stop = SonosLanBridge.buildStopArgs()
        assertEquals("<InstanceID>0</InstanceID>", stop)
    }

    @Test
    fun setVolumeAndMuteArgsFormatting() {
        val vol = SonosLanBridge.buildSetVolumeArgs(45, "Master")
        assertEquals("<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>45</DesiredVolume>", vol)

        val volClamped = SonosLanBridge.buildSetVolumeArgs(120, "Master")
        assertEquals("<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>100</DesiredVolume>", volClamped)

        val mute = SonosLanBridge.buildSetMuteArgs(true, "Master")
        assertEquals("<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>1</DesiredMute>", mute)

        val unmute = SonosLanBridge.buildSetMuteArgs(false, "Master")
        assertEquals("<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>0</DesiredMute>", unmute)
    }

    @Test
    fun httpStreamServerLifecycleAndEndpoint() {
        val url = SonosLanBridge.startHttpStreamServer(0)
        assertNotNull(url)
        assertTrue(url.contains("/api/v1/amp/sonos/stream.mp3"))

        val speaker = SonosSpeaker(
            coordinator = "RINCON_000E58A0B1C201400",
            ip = "192.168.1.115",
            name = "Stue Sonos",
        )
        SonosLanBridge.addDiscoveredSpeaker(speaker)
        assertEquals(1, SonosLanBridge.speakers.value.size)
        assertEquals("RINCON_000E58A0B1C201400", SonosLanBridge.speakers.value.first().coordinator)

        SonosLanBridge.stop()
        assertEquals(0, SonosLanBridge.speakers.value.size)
    }
}
