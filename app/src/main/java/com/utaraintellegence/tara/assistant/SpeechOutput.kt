package com.utaraintellegence.tara.assistant

interface SpeechOutput {
    fun speak(text: String)
    fun shutdown()
}
