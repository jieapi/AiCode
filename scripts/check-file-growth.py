#!/usr/bin/env python3
"""源码文件体积预警脚本。

扫描手写源码（Kotlin / Java / TS / JS / Python / Shell / C 系），按行数排序，
输出超过阈值的文件清单与 Top N。只做提示，不阻塞构建：

- 行数仅作代码审查提醒，不作 CI 门槛（见 CLAUDE.md「基本约定」）；
- 生成物与第三方内容不参与统计：build/、dist/、node_modules/、.vitepress/、
  plugin-official/、plugin-packages/、plugins/samples/*/pages/、app/src/main/assets/。

用法：python3 scripts/check-file-growth.py [--threshold 1500] [--top 20]
退出码恒为 0。
"""

import argparse
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

SOURCE_SUFFIXES = {
    ".kt", ".java", ".kts",
    ".ts", ".tsx", ".js", ".jsx",
    ".py", ".sh",
    ".c", ".cpp", ".h", ".rs", ".go",
}

SKIP_DIRS = {
    ".git", ".gradle", ".kotlin", ".vitepress", "__pycache__",
    "build", "dist", "node_modules",
}

# 相对 ROOT 的整目录跳过（生成物 / 第三方下载 / 内置压缩库）
SKIP_PATHS = {
    "plugin-official",
    "plugin-packages",
    os.path.join("app", "src", "main", "assets"),
}


def is_skipped(rel_path):
    parts = rel_path.split(os.sep)
    if any(part in SKIP_DIRS for part in parts):
        return True
    for path in SKIP_PATHS:
        if rel_path == path or rel_path.startswith(path + os.sep):
            return True
    # plugins/samples/*/pages/ 是示例插件的构建产物
    if len(parts) >= 4 and parts[0] == "plugins" and parts[1] == "samples" and parts[3] == "pages":
        return True
    return False


def count_lines(path):
    lines = 0
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            lines += chunk.count(b"\n")
    return lines


def main():
    parser = argparse.ArgumentParser(description="源码文件体积预警（不阻塞构建）")
    parser.add_argument("--threshold", type=int, default=1500, help="提醒阈值，默认 1500 行")
    parser.add_argument("--top", type=int, default=20, help="输出前 N 大文件，默认 20")
    args = parser.parse_args()

    files = []
    for dirpath, dirnames, filenames in os.walk(ROOT):
        rel_dir = os.path.relpath(dirpath, ROOT)
        if rel_dir != "." and is_skipped(rel_dir):
            dirnames[:] = []
            continue
        dirnames[:] = [
            d for d in dirnames
            if not is_skipped(d if rel_dir == "." else os.path.join(rel_dir, d))
        ]
        for name in filenames:
            if os.path.splitext(name)[1] in SOURCE_SUFFIXES:
                full = os.path.join(dirpath, name)
                files.append((count_lines(full), os.path.relpath(full, ROOT)))

    files.sort(reverse=True)
    over = [(lines, path) for lines, path in files if lines > args.threshold]

    print("源码体积预警（阈值 %d 行，共扫描 %d 个文件）" % (args.threshold, len(files)))
    if over:
        print("超过阈值的文件 %d 个：" % len(over))
        for lines, path in over:
            print("  %6d  %s" % (lines, path))
    else:
        print("没有文件超过阈值。")
    print("Top %d：" % args.top)
    for lines, path in files[: args.top]:
        print("  %6d  %s" % (lines, path))
    print("提示：行数仅作审查提醒，不作 CI 门槛；新增变体走注册表，不往枢纽文件加分支。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
