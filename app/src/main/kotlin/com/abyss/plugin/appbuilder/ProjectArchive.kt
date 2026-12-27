package com.abyss.plugin.appbuilder

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.abyss.plugin.appbuilder.precheck.ProjectInput
import com.abyss.plugin.appbuilder.precheck.ProjectShape
import com.abyss.plugin.appbuilder.runtime.ProjectRef
import com.abyss.plugin.appbuilder.templates.M3ProjectTemplates
import com.abyss.plugin.appbuilder.templates.M3Template
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 存储访问框架（SAF）目录树 → 预检特征 / 项目归档。全部方法在后台线程调用。
 *
 * 归档写入 Linux 会话工作区后由构建器自行解包（统一模板：导入项目 → 阶段执行 → 产物归集）。
 * 归档在内存中组装，所以对体积与文件数设上限，超限时带错误码失败，而不是悄悄丢文件。
 */
object ProjectArchive {

    const val MAX_ARCHIVE_BYTES: Long = 32L * 1024 * 1024
    const val MAX_FILES: Int = 4000
    const val CODE_TOO_LARGE: String = "E_PROJECT_TOO_LARGE"
    const val CODE_UNREADABLE: String = "E_PROJECT_UNREADABLE"

    private const val MAX_DEPTH = 8
    private val skippedDirs = setOf("build", ".gradle", ".git", ".idea", "node_modules")
    private val gradleFiles = setOf("build.gradle", "build.gradle.kts")
    private val settingsFiles = setOf("settings.gradle", "settings.gradle.kts")

    private class Entry(val id: String, val name: String, val isDir: Boolean)

    /** 遍历过程中累计的形态特征。 */
    private class Scan {
        var res = false
        var gradle = false
        var settings = false
        var moduleDirs = 0
        var java = false
        var kotlin = false
        var python = false
        var assetsHtml = false
        var visited = 0
    }

    /** 静态预检特征（导入即分析，零构建动作）。 */
    fun scan(context: Context, treeUri: Uri): ProjectShape.Features {
        val scan = Scan()
        try {
            walk(context, treeUri, DocumentsContract.getTreeDocumentId(treeUri), null, 0, scan, null, "")
        } catch (error: Exception) {
            throw unreadable("无法读取项目目录：${error.message}")
        }
        return ProjectShape.Features(
            hasResDir = scan.res,
            hasBuildGradle = scan.gradle,
            hasJavaSources = scan.java,
            hasKotlinSources = scan.kotlin,
            hasMultiModule = scan.settings && scan.moduleDirs >= 2,
            hasAssetsHtml = scan.assetsHtml,
            isAnpyraSubset = !scan.res && !scan.gradle && !scan.java && !scan.kotlin && scan.python,
        )
    }

    /** 把目录树打成 zip（跳过构建产物与版本库目录）。 */
    fun readArchive(context: Context, treeUri: Uri): ByteArray {
        val bytes = ByteArrayOutputStream()
        var total = 0L
        var files = 0
        try {
            ZipOutputStream(bytes).use { out ->
                walk(
                    context, treeUri, DocumentsContract.getTreeDocumentId(treeUri), null, 0, Scan(),
                    { path, entry ->
                        if (files >= MAX_FILES) throw tooLarge("文件数超过 $MAX_FILES")
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.id)
                        val input = context.contentResolver.openInputStream(fileUri)
                            ?: throw unreadable("无法打开文件：$path")
                        input.use { stream ->
                            out.putNextEntry(ZipEntry(path))
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = stream.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > MAX_ARCHIVE_BYTES) throw tooLarge("总大小超过 32 MB")
                                out.write(buffer, 0, read)
                            }
                            out.closeEntry()
                        }
                        files++
                    },
                    "",
                )
                out.finish()
            }
        } catch (error: IllegalStateException) {
            throw error
        } catch (error: Exception) {
            throw unreadable("无法读取项目目录：${error.message}")
        }
        if (files == 0) throw unreadable("项目目录中没有文件")
        return bytes.toByteArray()
    }

    private fun walk(
        context: Context,
        treeUri: Uri,
        parentId: String,
        dirName: String?,
        depth: Int,
        scan: Scan,
        sink: ((path: String, entry: Entry) -> Unit)?,
        parentPath: String,
    ) {
        if (depth > MAX_DEPTH) {
            if (sink != null) throw tooLarge("目录层级超过 $MAX_DEPTH 层")
            return
        }
        val children = children(context, treeUri, parentId)
        if (dirName == "res" && children.isNotEmpty()) scan.res = true
        if (dirName == "assets" && children.any { !it.isDir && it.name.endsWith(".html", ignoreCase = true) }) {
            scan.assetsHtml = true
        }
        for (entry in children) {
            scan.visited++
            if (scan.visited > MAX_FILES) {
                // 预检可以提前停下；归档不能悄悄缺文件，必须明确失败。
                if (sink != null) throw tooLarge("文件数超过 $MAX_FILES")
                break
            }
            val path = if (parentPath.isEmpty()) entry.name else "$parentPath/${entry.name}"
            if (entry.isDir) {
                if (entry.name in skippedDirs) continue
                walk(context, treeUri, entry.id, entry.name, depth + 1, scan, sink, path)
            } else {
                when {
                    entry.name in gradleFiles -> {
                        scan.gradle = true
                        if (depth == 1) scan.moduleDirs++
                    }
                    entry.name in settingsFiles -> scan.settings = true
                    entry.name.endsWith(".java", ignoreCase = true) -> scan.java = true
                    entry.name.endsWith(".kt", ignoreCase = true) -> scan.kotlin = true
                    entry.name.endsWith(".py", ignoreCase = true) -> scan.python = true
                }
                sink?.invoke(path, entry)
            }
        }
    }

    // ── 项目自动识别输入（文件清单 + 关键清单内容）与模板工程 ─────────────

    private const val TEMPLATE_SCHEME = "m3://"
    private const val MAX_KEY_FILE_BYTES = 64 * 1024
    private val keyFiles = setOf(
        "settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts",
        "AndroidManifest.xml", "package.json", "pubspec.yaml",
    )

    /** 模板工程的虚拟 Uri（不对应任何目录；构建时按模板即时打包）。 */
    fun templateUri(template: M3Template, packageName: String, appName: String): String =
        "$TEMPLATE_SCHEME${template.id}/$packageName?name=${Uri.encode(appName)}"

    fun isTemplate(treeUri: String): Boolean = treeUri.startsWith(TEMPLATE_SCHEME)

    /** 模板工程 → zip（纯本地，不需要运行环境）。 */
    fun templateZip(template: M3Template, appName: String, packageName: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            M3ProjectTemplates.files(template, appName, packageName).forEach { (path, content) ->
                out.putNextEntry(ZipEntry(path))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
            out.finish()
        }
        return bytes.toByteArray()
    }

    private data class TemplateRef(val template: M3Template, val packageName: String, val appName: String)

    private fun parseTemplate(treeUri: String): TemplateRef? {
        if (!isTemplate(treeUri)) return null
        val body = treeUri.removePrefix(TEMPLATE_SCHEME)
        val templateId = body.substringBefore('/')
        val rest = body.substringAfter('/', "")
        val packageName = rest.substringBefore('?')
        val appName = Uri.decode(rest.substringAfter("name=", ""))
        val template = M3Template.entries.firstOrNull { it.id == templateId } ?: return null
        return TemplateRef(template, packageName, appName)
    }

    /** 项目归档：模板工程按模板生成，普通目录打成 zip。 */
    fun archiveFor(context: Context, project: ProjectRef): ByteArray {
        val template = parseTemplate(project.treeUri)
        if (template != null) return templateZip(template.template, template.appName, template.packageName)
        return readArchive(context, Uri.parse(project.treeUri))
    }

    /** 自动识别的输入：相对路径清单 + 关键清单文件内容（各不超过 64KB）。 */
    fun scanProfile(context: Context, treeUri: Uri): ProjectInput {
        val paths = ArrayList<String>()
        val contents = HashMap<String, String>()
        try {
            walk(
                context, treeUri, DocumentsContract.getTreeDocumentId(treeUri), null, 0, Scan(),
                { path, entry ->
                    paths += path
                    // 项目根目录的流水线文件（builder.pipeline.json）也读入：有则「流水线」页多一个可选项。
                    if (path == com.abyss.plugin.appbuilder.pipeline.PipelineJson.FILE_NAME && path !in contents) {
                        readKeyFile(context, treeUri, entry)?.let { contents[path] = it }
                    }
                    if (entry.name in keyFiles && entry.name !in contents) {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.id)
                        val text = context.contentResolver.openInputStream(fileUri)?.use { stream ->
                            val buffer = ByteArray(MAX_KEY_FILE_BYTES)
                            var filled = 0
                            while (filled < buffer.size) {
                                val read = stream.read(buffer, filled, buffer.size - filled)
                                if (read < 0) break
                                filled += read
                            }
                            String(buffer, 0, filled, Charsets.UTF_8)
                        }
                        if (text != null) contents[path] = text
                    }
                },
                "",
            )
        } catch (error: IllegalStateException) {
            throw error
        } catch (error: Exception) {
            throw unreadable("无法读取项目目录：${error.message}")
        }
        return ProjectInput(files = paths, contents = contents)
    }

    private fun readKeyFile(context: Context, treeUri: Uri, entry: Entry): String? {
        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.id)
        return context.contentResolver.openInputStream(fileUri)?.use { stream ->
            val buffer = ByteArray(MAX_KEY_FILE_BYTES)
            var filled = 0
            while (filled < buffer.size) {
                val read = stream.read(buffer, filled, buffer.size - filled)
                if (read < 0) break
                filled += read
            }
            String(buffer, 0, filled, Charsets.UTF_8)
        }
    }

    /** 由识别输入推导预检特征（与目录遍历版 `scan` 同口径）。 */
    fun featuresOf(input: ProjectInput): ProjectShape.Features {
        val files = input.files.map { it.replace('\\', '/') }
        val basename = { path: String -> path.substringAfterLast('/') }
        val settings = files.any { basename(it) in settingsFiles }
        val moduleDirs = files.count { basename(it) in gradleFiles && it.count { c -> c == '/' } == 1 }
        val res = files.any { it.startsWith("res/") || it.contains("/res/") }
        val gradle = files.any { basename(it) in gradleFiles }
        val java = files.any { it.endsWith(".java", ignoreCase = true) }
        val kotlin = files.any { it.endsWith(".kt", ignoreCase = true) }
        val python = files.any { it.endsWith(".py", ignoreCase = true) }
        val assetsHtml = files.any { it.contains("assets/") && it.endsWith(".html", ignoreCase = true) }
        return ProjectShape.Features(
            hasResDir = res,
            hasBuildGradle = gradle,
            hasJavaSources = java,
            hasKotlinSources = kotlin,
            hasMultiModule = settings && moduleDirs >= 2,
            hasAssetsHtml = assetsHtml,
            isAnpyraSubset = !res && !gradle && !java && !kotlin && python,
        )
    }

    private fun children(context: Context, treeUri: Uri, parentId: String): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val result = ArrayList<Entry>()
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getString(idColumn) ?: continue
                val name = cursor.getString(nameColumn) ?: continue
                result += Entry(id, name, cursor.getString(mimeColumn) == DocumentsContract.Document.MIME_TYPE_DIR)
            }
        }
        return result
    }

    private fun tooLarge(detail: String): IllegalStateException =
        IllegalStateException("[$CODE_TOO_LARGE] $detail")

    private fun unreadable(detail: String): IllegalStateException =
        IllegalStateException("[$CODE_UNREADABLE] $detail")
}
