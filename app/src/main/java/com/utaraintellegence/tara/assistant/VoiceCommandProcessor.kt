package com.utaraintellegence.tara.assistant

import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class LaunchTarget {
    CAMERA,
    SETTINGS,
}

sealed interface VoiceCommand {
    data class Say(val text: String) : VoiceCommand
    data class Open(val target: LaunchTarget) : VoiceCommand
    data object StopSession : VoiceCommand
}

class VoiceCommandProcessor(
    private val locale: Locale = Locale("id", "ID"),
) {
    fun process(
        transcript: String,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): VoiceCommand {
        return when (normalize(transcript)) {
            "jam berapa sekarang", "jam berapa" -> VoiceCommand.Say(
                "Sekarang pukul ${DateTimeFormatter.ofPattern("HH.mm", locale).format(now)}."
            )
            "tanggal berapa sekarang",
            "hari ini tanggal berapa",
            "tanggal berapa",
            "tanggal hari ini" -> VoiceCommand.Say(
                "Hari ini tanggal ${DateTimeFormatter.ofPattern("d MMMM y", locale).format(now)}."
            )
            "buka kamera", "buka camera" -> VoiceCommand.Open(LaunchTarget.CAMERA)
            "buka pengaturan", "buka setelan", "buka settings" -> VoiceCommand.Open(LaunchTarget.SETTINGS)
            "bantuan", "tolong" -> VoiceCommand.Say(
                "Kamu bisa bertanya jam dan tanggal, meminta buka kamera atau pengaturan, " +
                    "mengatakan bantuan, atau mengatakan berhenti."
            )
            "berhenti",
            "berhenti mendengarkan",
            "hentikan mendengarkan",
            "stop" -> VoiceCommand.StopSession
            else -> VoiceCommand.Say("Maaf, aku belum memahami perintah itu. Coba ulangi.")
        }
    }

    private fun normalize(text: String): String {
        val withoutDiacritics = Normalizer.normalize(text.lowercase(locale), Normalizer.Form.NFD)
            .replace("\\p{M}+".toRegex(), "")
        return withoutDiacritics
            .replace("[^\\p{L}\\p{N}\\s]".toRegex(), " ")
            .trim()
            .replace("\\s+".toRegex(), " ")
    }
}
