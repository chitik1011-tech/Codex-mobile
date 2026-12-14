package dev.codex.core

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.*

private fun objectSchema(fields: Map<String, JsonObject>, required: Set<String> = fields.keys) =
    buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(fields))
        putJsonArray("required") { required.forEach { add(it) } }
        put("additionalProperties", false)
    }

private fun stringField(values: Collection<String> = emptyList()) = buildJsonObject {
    put("type", "string")
    if (values.isNotEmpty()) putJsonArray("enum") { values.forEach { add(it) } }
}

private fun arrayField(fields: Map<String, JsonObject>, limit: Int) = buildJsonObject {
    put("type", "array")
    put("items", objectSchema(fields))
    put("minItems", 1)
    put("maxItems", limit)
}

private fun JsonObject.string(key: String, limit: Int) = getValue(key).jsonPrimitive.let {
    require(it.isString && it.content.isNotBlank() && it.content.length <= limit)
    it.content
}

/** Compatible with the public Codex update_plan request shape. */
fun planningTool(onPlan: suspend (String) -> Unit = {}): Tool = object : Tool {
    private val marks = mapOf("pending" to "○", "in_progress" to "◉", "completed" to "✓")
    override val spec = ToolSpec(
        "update_plan", "Share your current checklist. Only one step can be in progress.",
        objectSchema(mapOf(
            "explanation" to stringField(),
            "plan" to arrayField(mapOf("step" to stringField(), "status" to stringField(marks.keys)), 24)
        ), setOf("plan")), Risk.READ
    )

    override suspend fun run(args: JsonObject): String {
        require(args.keys.all { it == "explanation" || it == "plan" })
        val steps = args.getValue("plan").jsonArray
        require(steps.size in 1..24)
        var active = 0
        val rendered = buildString {
            if ("explanation" in args) appendLine(args.string("explanation", 1200))
            for (step in steps) {
                val item = step.jsonObject
                require(item.size == 2)
                val status = item.string("status", 20)
                if (status == "in_progress") active++
                require(status in marks && active <= 1)
                appendLine(marks.getValue(status) + " " + item.string("step", 512))
            }
        }.trimEnd()
        onPlan(rendered)
        return rendered
    }
}

data class WorkerProgress(
    val id: String,
    val model: String,
    val task: String,
    val status: String,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0
)

/** One approved batch, independent contexts, a shared read-only view and no nested delegation. */
fun delegateTool(
    models: Map<String, Model>,
    tools: List<Tool>,
    onProgress: suspend (WorkerProgress) -> Unit = {}
): Tool {
    val allowed = models.toMap()
    require(allowed.isNotEmpty() && allowed.keys.all { it.isNotBlank() })
    val readOnly = tools.filter { it.spec.risk == Risk.READ && it.spec.name != "update_plan" }
    return object : Tool {
        override val spec = ToolSpec(
            "delegate_tasks", "Request up to three independent read-only reviews in parallel. Each worker uses separate provider requests and may incur charges. Use only models authorized by the user.",
            objectSchema(mapOf("tasks" to arrayField(mapOf(
                "model" to stringField(allowed.keys), "task" to stringField()
            ), 3))), Risk.NETWORK
        )

        override suspend fun run(args: JsonObject): String = supervisorScope {
            val tasks = args.getValue("tasks").jsonArray
            require(args.size == 1 && tasks.size in 1..3)
            val workers = tasks.map {
                val item = it.jsonObject
                val model = item.string("model", 1024)
                require(item.size == 2 && model in allowed)
                WorkerProgress(UUID.randomUUID().toString(), model, item.string("task", 4000), "Running")
            }
            val results = workers.map { worker ->
                async {
                    onProgress(worker)
                    try {
                        val runtime = AgentRuntime(allowed.getValue(worker.model), readOnly,
                            AgentPolicy(maxModelTurns = 5, maxTotalToolCalls = 12,
                                maxToolOutputChars = 9000, maxContextChars = 80_000)) { event ->
                            if (event is AgentEvent.ToolStarted) onProgress(worker.copy(status = event.name))
                        }
                        val result = runtime.run(worker.task)
                        onProgress(worker.copy(status = "Completed", inputTokens = result.inputTokens,
                            outputTokens = result.outputTokens))
                        result.finalMessage.text.take(6500)
                    } catch (cancelled: CancellationException) {
                        onProgress(worker.copy(status = "Cancelled"))
                        throw cancelled
                    } catch (_: Exception) {
                        onProgress(worker.copy(status = "Failed"))
                        "Worker failed"
                    }
                }
            }.awaitAll()
            buildJsonArray {
                results.forEachIndexed { index, value ->
                    addJsonObject {
                        put("index", index)
                        put("model", workers[index].model)
                        put("result", value)
                    }
                }
            }.toString()
        }
    }
}
