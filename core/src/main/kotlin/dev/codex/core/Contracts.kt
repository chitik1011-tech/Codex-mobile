package dev.codex.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable data class CallSpec(val id: String, val name: String, val args: JsonObject, val signature: String? = null)
@Serializable data class Message(
    val role: String, val text: String, val calls: List<CallSpec> = emptyList(),
    val callId: String? = null, val name: String? = null, val image: String? = null
)
@Serializable enum class Risk { READ, WRITE, EXECUTE, NETWORK, DESTRUCTIVE }
@Serializable data class ToolSpec(val name: String, val description: String, val schema: JsonObject, val risk: Risk)
interface Tool {
    val spec: ToolSpec
    suspend fun run(args: JsonObject): String
}
data class Reply(val message: Message, val inputTokens: Int = 0, val outputTokens: Int = 0)
fun interface Model {
    suspend fun complete(messages: List<Message>, tools: List<ToolSpec>, onText: suspend (String) -> Unit): Reply
}
