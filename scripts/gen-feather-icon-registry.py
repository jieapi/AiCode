#!/usr/bin/env python3
"""从 compose-icons feather 的 aar 生成 Feather 全量图标名称映射表。

用法：
    python3 scripts/gen-feather-icon-registry.py [--aar PATH] [--out PATH]

aar 缺省在 Gradle 缓存里找 `br.com.devsrsouza.compose.icons/feather-android`。
升级 compose-icons 版本后重跑一次即可同步新增图标。
"""

import argparse
import glob
import io
import os
import re
import sys
import zipfile

HEADER = """package com.aicode.core.ui

import androidx.compose.ui.graphics.vector.ImageVector
import compose.icons.FeatherIcons
{imports}

/** 由 scripts/gen-feather-icon-registry.py 从 compose-icons feather 生成的全量名称映射，勿手改。 */

private val DASH_RUNS = Regex("-+")

/** 归一化图标名：大小写、下划线与空格不敏感，`BarChart2`、`bar-chart-2` 与 `barChart2` 等价。 */
internal fun featherIconName(raw: String): String {
    val sb = StringBuilder()
    raw.trim().forEach { ch ->
        when {
            ch == '_' || ch == ' ' || ch == '-' -> sb.append('-')
            ch.isUpperCase() -> { sb.append('-'); sb.append(ch.lowercaseChar()) }
            ch.isDigit() -> { sb.append('-'); sb.append(ch) }
            else -> sb.append(ch)
        }
    }
    return sb.toString().replace(DASH_RUNS, "-").trim('-')
}

/** 按名称查 Feather 图标；未知名称返回 null。 */
fun featherIcon(raw: String): ImageVector? = when (featherIconName(raw)) {
{branches}
    else -> null
}
"""


def kebab(name: str) -> str:
    out = []
    for i, ch in enumerate(name):
        if ch.isupper() or ch.isdigit():
            if i > 0 and out and out[-1] != "-":
                out.append("-")
            out.append(ch.lower())
        else:
            out.append(ch)
    return "".join(out)


def find_aar() -> str:
    pattern = os.path.expanduser(
        "~/.gradle/caches/modules-2/files-2.1/br.com.devsrsouza.compose.icons/feather-android/*/*/feather-release.aar"
    )
    matches = sorted(glob.glob(pattern))
    if not matches:
        sys.exit("找不到 feather aar，请用 --aar 指定路径")
    return matches[-1]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--aar", help="feather-release.aar 路径")
    parser.add_argument("--out", default="app/src/main/java/com/aicode/core/ui/FeatherIcons.kt")
    args = parser.parse_args()

    aar = args.aar or find_aar()
    with zipfile.ZipFile(aar) as z:
        classes = z.read("classes.jar")
    with zipfile.ZipFile(io.BytesIO(classes)) as jar:
        names = sorted(
            re.search(r"feathericons/(\w+)Kt\.class$", n).group(1)
            for n in jar.namelist()
            if re.search(r"compose/icons/feathericons/(\w+)Kt\.class$", n)
        )

    imports = "\n".join(f"import compose.icons.feathericons.{n}" for n in names)
    branches = "\n".join(f'    "{kebab(n)}" -> FeatherIcons.{n}' for n in names)
    with open(args.out, "w", encoding="utf-8") as f:
        f.write(HEADER.replace("{imports}", imports).replace("{branches}", branches))
    print(f"生成 {args.out}：{len(names)} 个图标（来源 {aar}）")


if __name__ == "__main__":
    main()
