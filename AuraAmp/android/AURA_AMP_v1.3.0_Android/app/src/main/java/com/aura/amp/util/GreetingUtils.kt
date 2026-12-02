package com.aura.amp.util

import com.aura.amp.i18n.tr

import java.util.Calendar

object GreetingUtils {
    fun getGreeting(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 5..11 -> tr("Good Morning!")
            in 12..16 -> tr("Good Afternoon!")
            in 17..21 -> tr("Good Evening!")
            else -> tr("Good Night!")
        }
    }
}
