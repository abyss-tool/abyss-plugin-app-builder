package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.ExecRequest

/**
 * 流水线文件的编解码（`builder.pipeline.json`，schema `abyss-builder-pipeline-v1`）。
 *
 * 解码是严格的：未知字段、类型不符、模式非法都会报错并指出字段路径 —— 文件来自用户工程，
 * 按「可读但不信任」对待；错误列表直接展示给用户。编码用于把内置模板 / 当前选择导出成
 * 同一份文件（换成自己的步骤后再放回工程即可复用）。
 */
object PipelineJson {

    const val SCHEMA: String = "abyss-builder-pipeline-v1"

    /** 用户工程里的流水线文件名（放在项目根目录）。 */
    const val FILE_NAME: String = "builder.pipeline.json"

    /** 解码结果：成功时 [pipeline] 非空；失败时 [errors] 逐条可读。 */
    data class Decoded(val pipeline: PipelineSpec?, val errors: List<String>) {
        val ok: Boolean get() = pipeline != null && errors.isEmpty()
    }

    private val TOP_KEYS = setOf("schema", "id", "title", "summary", "includes", "steps", "artifact")
    private val STEP_KEYS = setOf(
        "id", "title", "argv", "cwd", "env", "inputs", "exclude", "outputs", "needs",
        "cache", "timeout", "retries", "if", "continueOnError",
    )

    fun decode(text: String): Decoded {
        val root = try {
            MiniJson.parse(text) as? JsonValue.Obj ?: return Decoded(null, listOf("顶层应是 JSON 对象"))
        } catch (error: MiniJson.JsonException) {
            return Decoded(null, listOf("JSON 语法错误：${error.message}"))
        } catch (error: Exception) {
            return Decoded(null, listOf("无法解析：${error.message}"))
        }
        val errors = ArrayList<String>()
        val members = root.members
        unknownKeys(members, TOP_KEYS, "顶层", errors)

        if (members["schema"].asString() != SCHEMA) {
            errors += "schema 必须是 \"$SCHEMA\"（当前：${members["schema"].asString() ?: "缺失"}）"
        }
        val id = members["id"].asString()
        if (id == null || !PathPatterns.isPipelineId(id)) {
            errors += "id 应为 1–64 位小写字母数字与连字符（如 my-app）"
        }
        val title = members["title"].asString()
        if (title.isNullOrBlank()) errors += "title 不能为空"
        val includes = members["includes"].asStringList()
        if (members.containsKey("includes") && includes == null) errors += "includes 应是字符串数组"
        includes?.forEach { include ->
            if (PipelineLibrary.include(include) == null) errors += "未知的步骤组 \"$include\"（可用：${PipelineLibrary.INCLUDE_IDS.joinToString("、")}）"
        }
        val artifact = members["artifact"].asString()
        if (artifact != null && artifact.isNotBlank() && !PathPatterns.isValid(artifact)) {
            errors += "artifact 不是合法的工作区相对路径模式：$artifact"
        }
        if (members.containsKey("artifact") && members["artifact"] !is JsonValue.Str) {
            errors += "artifact 应是字符串"
        }

        val stepsJson = members["steps"]
        if (stepsJson !is JsonValue.Arr) {
            errors += "steps 应是步骤数组"
        }
        val steps = (stepsJson as? JsonValue.Arr)?.items.orEmpty().mapIndexed { index, item ->
            decodeStep(item, "steps[$index]", errors)
        }.filterNotNull()

        if (errors.isNotEmpty()) return Decoded(null, errors)
        // 返回的是未展开的定义（includes 原样保留，运行前由 PipelineLibrary.resolve 按实际选项展开）；
        // 结构校验在展开视图上做：用户步骤可以依赖步骤组里的步骤（如 import）。
        val pipeline = PipelineSpec(
            id = id!!,
            title = title!!,
            summary = members["summary"].asString().orEmpty(),
            includes = includes.orEmpty(),
            steps = steps,
            artifact = artifact.orEmpty(),
        )
        val structural = PipelinePlanner.validate(PipelineLibrary.resolve(pipeline, RenderOptions()))
        return Decoded(if (structural.isEmpty()) pipeline else null, structural)
    }

    private fun decodeStep(item: JsonValue, where: String, errors: MutableList<String>): StepSpec? {
        val obj = item as? JsonValue.Obj
        if (obj == null) {
            errors += "$where 应是对象"
            return null
        }
        val before = errors.size
        val members = obj.members
        unknownKeys(members, STEP_KEYS, where, errors)
        if (members["id"].asString()?.let { PathPatterns.isStepId(it) } != true) {
            errors += "$where.id 应为 1–40 位小写字母数字与连字符"
        }
        val argv = members["argv"].asStringList()
        if (argv == null || argv.isEmpty()) {
            errors += "$where.argv 应是非空的字符串数组（命令参数逐项列出）"
        } else if (argv.any { it.isBlank() }) {
            errors += "$where.argv 的元素不能为空白"
        }
        val cwd = members["cwd"].asString()
        if (cwd != null && !PathPatterns.isRelative(cwd)) errors += "$where.cwd 必须是工作区内相对路径"
        if (members.containsKey("cwd") && members["cwd"] !is JsonValue.Str) errors += "$where.cwd 应是字符串"

        val env = LinkedHashMap<String, String>()
        val envJson = members["env"]
        if (envJson != null) {
            val obj2 = envJson as? JsonValue.Obj
            if (obj2 == null) {
                errors += "$where.env 应是「键 → 字符串值」的对象"
            } else {
                for ((key, value) in obj2.members) {
                    val text = value.asString()
                    if (text == null) {
                        errors += "$where.env.$key 的值应是字符串"
                    } else {
                        env[key] = text
                    }
                }
            }
        }
        fun list(key: String): List<String> {
            val value = members[key] ?: return emptyList()
            val items = value.asStringList()
            if (items == null) {
                errors += "$where.$key 应是字符串数组"
                return emptyList()
            }
            items.filterNot { PathPatterns.isValid(it) }.forEach { errors += "$where.$key 含非法路径模式：$it" }
            return items
        }
        val needs = list("needs")
        val inputs = list("inputs")
        val exclude = list("exclude")
        val outputs = list("outputs")

        val cache = members["cache"]?.let { raw ->
            val text = raw.asString()
            val policy = text?.let { CachePolicy.fromId(it) }
            if (policy == null) {
                errors += "$where.cache 应是 auto / always / never"
                null
            } else {
                policy
            }
        } ?: CachePolicy.AUTO
        val condition = members["if"]?.let { raw ->
            val text = raw.asString()
            val value = text?.let { StepCondition.fromId(it) }
            if (value == null) {
                errors += "$where.if 应是 always / inputs-exist"
                null
            } else {
                value
            }
        } ?: StepCondition.ALWAYS
        val timeout = members["timeout"]?.let { raw ->
            val value = raw.asInt()
            if (value == null || value !in 1..ExecRequest.MAX_TIMEOUT_SEC) {
                errors += "$where.timeout 应是 1..${ExecRequest.MAX_TIMEOUT_SEC} 的整数（秒）"
                null
            } else {
                value
            }
        } ?: ExecRequest.MAX_TIMEOUT_SEC
        val retries = members["retries"]?.let { raw ->
            val value = raw.asInt()
            if (value == null || value !in 0..MAX_RETRIES) {
                errors += "$where.retries 应是 0..$MAX_RETRIES 的整数"
                null
            } else {
                value
            }
        } ?: 0
        val continueOnError = members["continueOnError"]?.let { raw ->
            raw.asBool() ?: run {
                errors += "$where.continueOnError 应是 true / false"
                false
            }
        } ?: false

        if (errors.size != before) return null
        return StepSpec(
            id = members["id"].asString()!!,
            title = members["title"].asString()?.takeIf { it.isNotBlank() } ?: members["id"].asString()!!,
            argv = argv!!,
            cwd = cwd.orEmpty(),
            env = env,
            inputs = inputs,
            exclude = exclude,
            outputs = outputs,
            needs = needs,
            cache = cache,
            timeoutSec = timeout,
            retries = retries,
            condition = condition,
            continueOnError = continueOnError,
        )
    }

    private fun unknownKeys(members: Map<String, JsonValue>, allowed: Set<String>, where: String, errors: MutableList<String>) {
        members.keys.filterNot { it in allowed }.forEach { errors += "$where 含未知字段 \"$it\"" }
    }

    const val MAX_RETRIES: Int = 5

    fun encode(pipeline: PipelineSpec, pretty: Boolean = true): String {
        val root = LinkedHashMap<String, JsonValue>()
        root["schema"] = JsonValue.Str(SCHEMA)
        root["id"] = JsonValue.Str(pipeline.id)
        root["title"] = JsonValue.Str(pipeline.title)
        if (pipeline.summary.isNotBlank()) root["summary"] = JsonValue.Str(pipeline.summary)
        if (pipeline.includes.isNotEmpty()) root["includes"] = JsonValue.Arr(pipeline.includes.map { JsonValue.Str(it) })
        root["steps"] = JsonValue.Arr(pipeline.steps.map(::encodeStep))
        if (pipeline.artifact.isNotBlank()) root["artifact"] = JsonValue.Str(pipeline.artifact)
        val value = JsonValue.Obj(root)
        return (if (pretty) MiniJson.writePretty(value) else MiniJson.write(value)) + "\n"
    }

    private fun encodeStep(step: StepSpec): JsonValue {
        val members = LinkedHashMap<String, JsonValue>()
        members["id"] = JsonValue.Str(step.id)
        members["title"] = JsonValue.Str(step.title)
        members["argv"] = JsonValue.Arr(step.argv.map { JsonValue.Str(it) })
        if (step.cwd.isNotBlank()) members["cwd"] = JsonValue.Str(step.cwd)
        if (step.env.isNotEmpty()) {
            members["env"] = JsonValue.Obj(LinkedHashMap(step.env.toSortedMap().mapValues { JsonValue.Str(it.value) }))
        }
        if (step.inputs.isNotEmpty()) members["inputs"] = JsonValue.Arr(step.inputs.map { JsonValue.Str(it) })
        if (step.exclude.isNotEmpty()) members["exclude"] = JsonValue.Arr(step.exclude.map { JsonValue.Str(it) })
        if (step.outputs.isNotEmpty()) members["outputs"] = JsonValue.Arr(step.outputs.map { JsonValue.Str(it) })
        if (step.needs.isNotEmpty()) members["needs"] = JsonValue.Arr(step.needs.map { JsonValue.Str(it) })
        if (step.cache != CachePolicy.AUTO) members["cache"] = JsonValue.Str(step.cache.id)
        if (step.timeoutSec != ExecRequest.MAX_TIMEOUT_SEC) members["timeout"] = JsonValue.Num(step.timeoutSec.toString())
        if (step.retries != 0) members["retries"] = JsonValue.Num(step.retries.toString())
        if (step.condition != StepCondition.ALWAYS) members["if"] = JsonValue.Str(step.condition.id)
        if (step.continueOnError) members["continueOnError"] = JsonValue.Bool(true)
        return JsonValue.Obj(members)
    }
}
