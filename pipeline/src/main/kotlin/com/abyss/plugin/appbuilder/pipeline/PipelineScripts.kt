package com.abyss.plugin.appbuilder.pipeline

/**
 * 会话内的固定脚本（在 Linux 运行环境的工作区根执行，依赖 Alpine busybox 自带的
 * find / sort / xargs / sha256sum / cp / tar）。
 *
 * 纪律：
 *  - 脚本正文是常量，**不拼接任何用户输入**；步骤 id、缓存键、路径模式都只经位置参数传入
 *    （`sh -c <脚本> builder-pipeline <参数...>`），路径模式另由 [PathPatterns] 做字符白名单；
 *  - 路径模式交给 `find -path` 解释：`*` / `?` 跨目录匹配（`project` 后接 `/` 与两个星号 = project 下全部文件）；
 *  - 退出码约定：0 成功；3 = 缓存条目缺失 / 声明了输出但没有产生文件；4 = 校验找不到产物 / 缓存载荷损坏；
 *    5 = 产物为空文件。编排器对这些码逐个解释，不会把它们当成命令崩溃。
 *
 * 书写约定：脚本里的 `$` 统一写成 `§`，由 [sh] 还原 —— 这样脚本正文可以放进 Kotlin 原始字符串。
 * 这些脚本由 PipelineScriptsTest 在真实的 Alpine busybox 下执行一遍（CI 的 pipeline-scripts 作业）。
 */
object PipelineScripts {

    const val SCRIPT_NAME: String = "builder-pipeline"
    const val CACHE_DIR: String = ".builder/cache"
    const val CACHE_ARCHIVE: String = ".builder/cache.tgz"

    /** 缓存条目不存在，或声明了输出但步骤没有产生任何文件。 */
    const val EXIT_NO_CACHE_ENTRY: Int = 3

    /** 校验找不到产物，或缓存载荷缺文件。 */
    const val EXIT_MISSING: Int = 4

    /** 产物是空文件。 */
    const val EXIT_EMPTY: Int = 5

    private fun sh(body: String): String = body.trimIndent().replace('§', '$') + "\n"

    /** 固定脚本的调用参数。 */
    fun argv(script: String, args: List<String>): List<String> = listOf("sh", "-c", script, SCRIPT_NAME) + args

    /** 输入指纹：`fingerprint.sh <输入模式...> [-- <排除模式...>]` → 每个文件一行「sha256  路径」（按路径排序）。 */
    val FINGERPRINT: String = sh(
        """
        set -e
        mode=inc
        for a in "§@"; do
          [ "§a" = "--" ] && break
          find . -type f -path "./§a"
        done | LC_ALL=C sort | while IFS= read -r f; do
          mode=inc
          for a in "§@"; do
            if [ "§a" = "--" ]; then mode=ex; continue; fi
            if [ "§mode" = ex ]; then case "§f" in ./§a) f=""; break ;; esac; fi
          done
          [ -n "§f" ] && printf '%s\0' "§f"
        done | xargs -0 -r sha256sum
        """,
    )

    /** 存入缓存：`store.sh <缓存键> <输出模式...>`（幂等；无输出退出码 3）。 */
    val STORE: String = sh(
        """
        set -e
        key=§1
        dir=".builder/cache/§key"
        [ -d "§dir" ] && exit 0
        shift
        mkdir -p .builder/cache
        tmp=".builder/cache/.tmp.§§"
        rm -rf "§tmp"
        mkdir -p "§tmp/o"
        for g in "§@"; do find . -type f -path "./§g"; done | LC_ALL=C sort | while IFS= read -r f; do
          f="§{f#./}"
          mkdir -p "§tmp/o/§(dirname "§f")"
          cp -p "§f" "§tmp/o/§f"
          printf '%s\n' "§f"
        done > "§tmp/files"
        if [ ! -s "§tmp/files" ]; then
          rm -rf "§tmp"
          echo "no-output"
          exit 3
        fi
        mv "§tmp" "§dir"
        echo "stored §key §(wc -l < "§dir/files")"
        """,
    )

    /** 从缓存放回：`restore.sh <缓存键>`（条目缺失退出码 3，载荷缺文件退出码 4）。 */
    val RESTORE: String = sh(
        """
        set -e
        key=§1
        dir=".builder/cache/§key"
        [ -f "§dir/files" ] || exit 3
        while IFS= read -r f; do
          [ -f "§dir/o/§f" ] || exit 4
          mkdir -p "§(dirname "§f")"
          cp -p "§dir/o/§f" "§f"
        done < "§dir/files"
        echo "restored §key §(wc -l < "§dir/files")"
        """,
    )

    /** 缓存淘汰：`prune.sh <上限 KiB>` —— 超限时按条目新旧（旧→新）删除。 */
    val PRUNE: String = sh(
        """
        set -e
        cd .builder/cache 2>/dev/null || exit 0
        rm -rf .tmp.*
        limit=§1
        total=§(du -sk . | cut -f1)
        for d in §(ls -tr); do
          [ "§total" -le "§limit" ] && break
          sz=§(du -sk "§d" | cut -f1)
          rm -rf "§d"
          total=§((total - sz))
          echo "evicted §d"
        done
        echo "cache §{total}K"
        """,
    )

    /** 定位产物：`locate.sh <路径模式>` → 命中的文件按路径排序，一行一个。 */
    val LOCATE: String = sh(
        """
        set -e
        find . -type f -path "./§1" | LC_ALL=C sort
        """,
    )

    /** 产物校验：`verify.sh <路径模式>` → 每个命中文件一行「sha256 大小 路径」；找不到退出码 4，空文件退出码 5。 */
    val VERIFY: String = sh(
        """
        set -e
        find . -type f -path "./§1" | LC_ALL=C sort | {
          n=0
          while IFS= read -r f; do
            f="§{f#./}"
            size=§(wc -c < "§f")
            [ "§size" -gt 0 ] || { echo "empty §f"; exit 5; }
            sha=§(sha256sum "§f" | cut -d ' ' -f 1)
            echo "§sha §size §f"
            n=§((n + 1))
          done
          [ "§n" -gt 0 ] || { echo "no match"; exit 4; }
        }
        """,
    )

    /** 导出缓存为 `.builder/cache.tgz`（没有缓存时输出 none）。 */
    val CACHE_EXPORT: String = sh(
        """
        set -e
        mkdir -p .builder
        rm -f .builder/cache.tgz
        [ -d .builder/cache ] || { echo none; exit 0; }
        tar -czf .builder/cache.tgz -C .builder cache
        echo ok
        """,
    )

    /** 回灌缓存（工作区里没有 cache.tgz 时输出 none）。 */
    val CACHE_IMPORT: String = sh(
        """
        set -e
        mkdir -p .builder
        [ -f .builder/cache.tgz ] || { echo none; exit 0; }
        tar -xzf .builder/cache.tgz -C .builder
        rm -f .builder/cache.tgz
        echo ok
        """,
    )

    /** 导出缓存包的读取路径（会话工作区内相对）。 */
    val ALL: List<Pair<String, String>> = listOf(
        "fingerprint" to FINGERPRINT,
        "store" to STORE,
        "restore" to RESTORE,
        "prune" to PRUNE,
        "locate" to LOCATE,
        "verify" to VERIFY,
        "cache-export" to CACHE_EXPORT,
        "cache-import" to CACHE_IMPORT,
    )
}
