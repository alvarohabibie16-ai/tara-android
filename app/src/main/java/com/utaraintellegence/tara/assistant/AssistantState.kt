package com.utaraintellegence.tara.assistant

enum class AssistantState {
    STANDBY,
    WAKE_WORD_DETECTED,
    SPEAKING,
    LISTENING,
    PROCESSING,
    ERROR,
}
