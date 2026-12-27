package com.abyss.plugin.appbuilder.pipeline

import java.security.MessageDigest

/**
 * 内容寻址的缓存键（纯函数）：
 *
 *  cacheKey = sha256( 盐 ‖ 步骤定义指纹 ‖ 输入内容摘要 )
 *
 *  - 步骤定义指纹：命令 / 目录 / 环境变量 / 输入输出模式 / 条件（见 [StepSpec.definition]）；
 *  - 输入内容摘要：指纹脚本输出的规范化清单（每个输入文件一行「sha256  路径」，按路径排序）再哈希；
 *  - 盐：不在输入文件里、但会影响产物的环境因素（工具链版本、编排器版本），由调用方提供。
 *
 * 键只由内容决定，所以旧缓存、别的分支或别的工程带回的缓存条目最多「未命中」，不会给出错误产物；
 * 条目载荷缺失 / 损坏由放回脚本以退出码报告，编排器据此改判为未命中并真正执行步骤。
 */
object CacheKeys {

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** 指纹脚本输出 → 规范化清单：去掉 `./` 前缀、丢弃无法解析的行、按路径排序（与脚本的输出顺序无关）。 */
    fun normalizeListing(raw: String): String = raw.lines()
        .map { it.trim() }
        .filter { it.length > 64 && it[64] == ' ' && it.substring(0, 64).all { c -> c.isDigit() || c in 'a'..'f' } }
        .map { it.substring(0, 64) + "  " + it.substring(65).trim().removePrefix("./") }
        .sortedBy { it.substringAfter("  ") }
        .joinToString("\n")

    fun inputDigest(listing: String): String = sha256Hex(normalizeListing(listing))

    fun cacheKey(step: StepSpec, inputDigest: String, salt: String): String =
        sha256Hex(listOf(salt, step.definition().joinToString("\u0002"), inputDigest).joinToString("\n"))

    /** 界面上展示的短键。 */
    fun short(key: String): String = key.take(12)
}
