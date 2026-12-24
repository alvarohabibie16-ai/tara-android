package com.utaraintellegence.tara.assistant

data class WebSearchResult(
    val title: String,
    val url: String,
    val summary: String,
)

data class NotificationSummary(
    val packageName: String,
    val title: String?,
    val text: String?,
    val timestampMillis: Long,
)

data class Reminder(
    val id: String,
    val text: String,
    val triggerAtMillis: Long,
)

data class ConfirmableAction(
    val description: String,
)

interface SpeechToTextModule {
    fun start(onPartialResult: (String) -> Unit, onFinalResult: (String) -> Unit, onError: (Throwable) -> Unit)
    fun stop()
}

interface ConversationModule {
    suspend fun replyTo(userText: String): String
}

interface WebSearchModule {
    suspend fun search(query: String): List<WebSearchResult>
}

interface ReminderModule {
    suspend fun schedule(reminder: Reminder)
    suspend fun cancel(reminderId: String)
}

interface AppLauncherModule {
    fun launch(packageName: String): Boolean
}

interface NotificationReaderModule {
    fun recentNotifications(): List<NotificationSummary>
}

interface MessageReplyDraftModule {
    suspend fun draftReply(messageText: String): String
}

fun interface UserConfirmationGate {
    suspend fun confirm(action: ConfirmableAction): Boolean
}
