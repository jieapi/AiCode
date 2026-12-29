#!/usr/bin/env python3
"""推送前脚本级聚合检查脚本。

按 .github/workflows/ci.yml 的顺序执行 CI 挂载的全部脚本检查（不含 Gradle 冒烟编译与单元测试）：

  1. 迁移版本号对账                 python3 scripts/check_migrations.py
  2. 插件 host 方法表对账            node scripts/check-host-methods.mjs
  3. 插件页面桥对账                  node scripts/check-page-bridge.mjs
  4. 插件页面主题变量对账            node scripts/check-theme-tokens.mjs
  5. 插件清单 schema 对账            node scripts/check-plugin-manifests.mjs
  6. 插件脚手架自测                  node scripts/test-plugin-create.cjs
  7. 插件调试 CLI 自测               node scripts/test-plugin-dev-cli.cjs
  8. hook 事件对账                   node scripts/sync-hook-events.mjs --check
  9. 主题图标键对账                  node scripts/sync-theme-icons.mjs --check
 10. 源码体积预警（非阻塞）          python3 scripts/check-file-growth.py
 11. 容器镜像同步脚本自测            python3 scripts/sync-container-images.py --self-test

默认一项失败后继续跑完其余项，最后汇总失败项并返回非零退出码。

用法：
  python3 scripts/check_all.py          # 跑一遍全部脚本检查
  python3 scripts/check_all.py -v       # 同时打印每项检查的完整输出
退出码：0 全部通过；1 有检查失败。
"""

import argparse
import os
import shlex
import subprocess
import sys
import time
from dataclasses import dataclass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

PYTHON = sys.executable
NODE = "node"

FAILURE_TAIL_LINES = 60


@dataclass(frozen=True)
class Check:
    title: str
    cmd: tuple


# 顺序与 .github/workflows/ci.yml 的脚本步骤保持一致
CHECKS = (
    Check("迁移版本号对账", (PYTHON, "scripts/check_migrations.py")),
    Check("插件 host 方法表对账", (NODE, "scripts/check-host-methods.mjs")),
    Check("插件页面桥对账", (NODE, "scripts/check-page-bridge.mjs")),
    Check("插件页面主题变量对账", (NODE, "scripts/check-theme-tokens.mjs")),
    Check("插件清单 schema 对账", (NODE, "scripts/check-plugin-manifests.mjs")),
    Check("插件脚手架自测", (NODE, "scripts/test-plugin-create.cjs")),
    Check("插件调试 CLI 自测", (NODE, "scripts/test-plugin-dev-cli.cjs")),
    Check("hook 事件对账", (NODE, "scripts/sync-hook-events.mjs", "--check")),
    Check("主题图标键对账", (NODE, "scripts/sync-theme-icons.mjs", "--check")),
    Check("源码体积预警（非阻塞）", (PYTHON, "scripts/check-file-growth.py")),
    Check("容器镜像同步脚本自测", (PYTHON, "scripts/sync-container-images.py", "--self-test")),
)


def format_cmd(cmd):
    if os.name == "nt":
        return subprocess.list2cmdline(list(cmd))
    return shlex.join(cmd)


def last_nonblank_line(text):
    for line in reversed(text.splitlines()):
        stripped = line.strip()
        if stripped:
            return stripped
    return ""


def dump_output(text, max_lines=None):
    lines = text.splitlines()
    if max_lines is not None and len(lines) > max_lines:
        omitted = len(lines) - max_lines
        print("        ...（省略前 %d 行，完整输出可单独运行该命令查看）" % omitted)
        lines = lines[-max_lines:]
    for line in lines:
        print("        " + line)


def run_check(check):
    started = time.monotonic()
    try:
        proc = subprocess.run(
            list(check.cmd),
            cwd=ROOT,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        code = proc.returncode
        output = proc.stdout
    except FileNotFoundError as exc:
        code = 127
        output = "找不到命令：%s（%s）" % (check.cmd[0], exc)
    return code, output, time.monotonic() - started


def main(argv=None):
    parser = argparse.ArgumentParser(description="按 CI 挂载项执行推送前脚本级聚合检查")
    parser.add_argument("-v", "--verbose", action="store_true", help="每项都打印完整输出")
    args = parser.parse_args(argv)

    print("CI 脚本检查：共 %d 项" % len(CHECKS), flush=True)
    started = time.monotonic()
    passed = []
    failed = []

    for index, check in enumerate(CHECKS, 1):
        print("[%2d/%d] %s" % (index, len(CHECKS), check.title), flush=True)
        code, output, elapsed = run_check(check)
        if code == 0:
            passed.append(check)
            summary = last_nonblank_line(output)
            line = "        通过（%.1fs）" % elapsed
            if summary:
                line += " " + summary
            print(line, flush=True)
            if args.verbose and output.strip():
                dump_output(output)
        else:
            failed.append((check, code))
            print("        失败（exit %d，%.1fs）" % (code, elapsed), flush=True)
            if output.strip():
                dump_output(output, None if args.verbose else FAILURE_TAIL_LINES)

    total_elapsed = time.monotonic() - started
    print()
    print(
        "汇总：%d 项检查，%d 通过，%d 失败，耗时 %.1fs"
        % (len(CHECKS), len(passed), len(failed), total_elapsed)
    )
    if failed:
        print("失败项：")
        for check, code in failed:
            print("  - %s（exit %d）：%s" % (check.title, code, format_cmd(check.cmd)))
        return 1
    print("全部通过。")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print("\n已中断。")
        sys.exit(130)
