package no.aura.connect.tailnet

import android.content.Context
import android.content.pm.PackageManager

fun tailnetDeviceType(context: Context): TailnetDeviceType = TailnetDeviceType.forAndroid(
    context.resources.configuration.smallestScreenWidthDp,
    context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEVISION),
)
