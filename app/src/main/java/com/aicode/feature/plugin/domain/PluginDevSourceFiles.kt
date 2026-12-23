package com.aicode.feature.plugin.domain

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * 开发目录里的「源码文件」判定：依赖、构建产物与编辑器目录不计入。
 * 开发模式的时间戳比较、目录指纹与监听过滤都复用同一份忽略规则。
 */
object PluginDevSourceFiles {
    /** 不参与源码统计的目录名；任一路径段命中即整棵子树跳过。 */
    val IGNORED_DIR_NAMES: Set<String> = setOf(
        ".git", ".idea", ".vscode",
        "node_modules", ".venv", "venv", "__pycache__",
        "dist", "build", ".cache"
    )

    /** 读取 [dir] 下的源码文件；[dir] 自身不存在时返回空序列。 */
    fun of(dir: File): Sequence<File> = sequence {
        if (!dir.isDirectory) return@sequence
        val ignored = IGNORED_DIR_NAMES
        dir.walkTopDown()
            .onEnter { it.name !in ignored }
            .filter { it.isFile }
            .forEach { yield(it) }
    }

    /** 源码文件的最新修改时间；没有源码时为 0。 */
    fun lastModified(dir: File): Long = of(dir).maxOfOrNull { it.lastModified() } ?: 0L

    /** [relativePath] 下的源码文件最新修改时间，用于判断某一部分是否变化。 */
    fun lastModifiedUnder(dir: File, relativePath: String): Long =
        of(File(dir, relativePath)).maxOfOrNull { it.lastModified() } ?: 0L

    /** 源码目录内容指纹：路径 + 内容哈希，依赖与构建产物不影响结果。 */
    fun fingerprint(dir: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val root = dir.canonicalFile
        of(root).sortedBy { it.relativeTo(root).invariantSeparatorsPath }.forEach { file ->
            digest.update(file.relativeTo(root).invariantSeparatorsPath.toByteArray(Charsets.UTF_8))
            digest.update(file.readBytes())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 开发项目的运行期依赖由开发者在项目目录自行安装。这里只判断「声明了依赖但目录里没有」，
     * 返回应执行的安装命令；不需要安装或已经就绪时返回 null。
     *
     * - 清单 `runtime.dependencies` 声明 pip 时看 `.venv/bin/python`；
     * - `package.json` 声明了 `dependencies` / `devDependencies` 时看 `node_modules`。
     */
    fun missingDependencyCommand(dir: File, dependency: PluginDependencyRef?): String? {
        if (dependency?.tool == "pip") {
            if (File(dir, ".venv/bin/python").isFile) return null
            val requirements = dependency.file.takeIf { it.isNotBlank() }
            return "python3 -m venv .venv" +
                (requirements?.let { " && .venv/bin/pip install -r $it" } ?: "")
        }
        val packageJson = File(dir, "package.json")
        if (!packageJson.isFile || File(dir, "node_modules").isDirectory) return null
        val declared = runCatching {
            val root = Json.parseToJsonElement(packageJson.readText()).jsonObject
            listOf("dependencies", "devDependencies").any { key ->
                root[key]?.jsonObject?.isEmpty() == false
            }
        }.getOrDefault(false)
        return if (declared) "npm install" else null
    }
}
