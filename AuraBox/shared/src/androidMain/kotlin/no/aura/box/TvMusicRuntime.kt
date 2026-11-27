package no.aura.box

import android.content.Context
import no.aura.box.jvm.AndroidEnv
import no.aura.box.jvm.JvmExtensions
import no.aura.cortex.AuraConnect

fun androidTvMusicRuntime(context: Context): AuraExtensions =
    JvmExtensions(AndroidEnv(context.applicationContext, "AuraBox TV", AuraConnect.DeviceType.TV))
