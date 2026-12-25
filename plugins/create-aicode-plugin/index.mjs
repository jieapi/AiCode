#!/usr/bin/env node
// create-aicode-plugin：从包内的官方模板生成 AiCode 插件项目（TypeScript + Vue）。
// 模板只维护一份，就在本包的 template/ 目录里，随包发布到 npm。
// 用法：npm create aicode-plugin@latest <目录名> [-- --id <插件ID> --name <名称> --name-zh <中文名> --no-pages --yes]
import { cp, mkdir, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline/promises';
import { stdin, stdout } from 'node:process';

/** 与宿主 PluginManifestParser 的插件 ID 规则一致：两段小写字母 / 数字 / 连字符，以点分隔。 */
const PLUGIN_ID = /^[a-z][a-z0-9-]{0,31}\.[a-z][a-z0-9-]{0,31}$/;
const DIR_NAME = /^[A-Za-z0-9][A-Za-z0-9._-]*$/;

const templateDir = path.join(path.dirname(fileURLToPath(import.meta.url)), 'template');

const HELP = `用法：npm create aicode-plugin@latest <目录名> [选项]

选项：
  --id <插件ID>       两段小写字母 / 数字 / 连字符，以点分隔，例如 community.demo-kit
  --name <名称>       插件显示名称（默认语言）
  --name-zh <中文名>  简体中文显示名称
  --pages | --no-pages
                     是否生成页面示例（配置页、设置页入口、顶栏菜单入口，默认生成）
  --yes, -y           全部使用默认值，不交互
  --help, -h          显示本说明

在终端里进入 AiCode 开发目录（~/.aicode/plugin-dev）后运行，生成的项目会直接出现在「开发中」列表。
`;

function parseArgs(argv) {
  const options = { dir: null, id: null, name: null, nameZh: null, pages: null, yes: false, help: false };
  const value = (flag, index) => {
    const next = argv[index + 1];
    if (next == null) throw new Error(`${flag} 需要一个值`);
    return next;
  };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--help' || arg === '-h') options.help = true;
    else if (arg === '--yes' || arg === '-y') options.yes = true;
    else if (arg === '--pages') options.pages = true;
    else if (arg === '--no-pages') options.pages = false;
    else if (arg === '--id') {
      options.id = value('--id', i);
      i += 1;
    } else if (arg.startsWith('--id=')) options.id = arg.slice('--id='.length);
    else if (arg === '--name') {
      options.name = value('--name', i);
      i += 1;
    } else if (arg.startsWith('--name=')) options.name = arg.slice('--name='.length);
    else if (arg === '--name-zh') {
      options.nameZh = value('--name-zh', i);
      i += 1;
    } else if (arg.startsWith('--name-zh=')) options.nameZh = arg.slice('--name-zh='.length);
    else if (arg.startsWith('-')) throw new Error(`未知参数：${arg}`);
    else if (options.dir == null) options.dir = arg;
    else throw new Error(`多余的参数：${arg}`);
  }
  return options;
}

function defaultId(dirName) {
  const part = dirName.toLowerCase().replace(/[^a-z0-9-]/g, '-').replace(/^-+|-+$/g, '').slice(0, 32) || 'plugin';
  return `example.${part}`;
}

function defaultName(dirName) {
  const words = dirName.split(/[-_.\s]+/).filter(Boolean);
  const title = words.map((word) => word.charAt(0).toUpperCase() + word.slice(1)).join(' ');
  return title || 'AiCode Plugin';
}

function packageName(dirName) {
  const name = dirName.toLowerCase().replace(/[^a-z0-9-]/g, '-').replace(/^-+|-+$/g, '');
  return `aicode-plugin-${name || 'project'}`;
}

async function isEmptyDir(dir) {
  let entries;
  try {
    entries = await readdir(dir);
  } catch {
    return true;
  }
  return entries.length === 0;
}

async function copyTemplate(target, replacements) {
  await mkdir(target, { recursive: true });
  await cp(templateDir, target, { recursive: true });
  await replaceIn(target, replacements);
}

/** 模板里的示例标识按生成参数替换；只处理文本文件。 */
async function replaceIn(dir, replacements) {
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      await replaceIn(full, replacements);
      continue;
    }
    if (!/\.(json|ts|vue|html|mjs|md)$/.test(entry.name)) continue;
    let text = await readFile(full, 'utf8');
    for (const [from, to] of replacements) text = text.split(from).join(to);
    await writeFile(full, text);
  }
}

async function ask(question, fallback, rl) {
  if (!rl) return fallback;
  const suffix = fallback ? ` (${fallback})` : '';
  const answer = (await rl.question(`${question}${suffix}: `)).trim();
  return answer || fallback;
}

async function askPluginId(fallback, rl) {
  for (;;) {
    const id = await ask('插件 ID（两段，以点分隔）', fallback, rl);
    if (PLUGIN_ID.test(id)) return id;
    if (!rl) throw new Error(`插件 ID 不合法：${id}，需形如 community.demo-kit`);
    console.log('  插件 ID 需为两段小写字母 / 数字 / 连字符，以点分隔，例如 community.demo-kit');
  }
}

async function askYesNo(question, fallback, rl) {
  if (!rl) return fallback;
  for (;;) {
    const hint = fallback ? 'Y/n' : 'y/N';
    const answer = (await rl.question(`${question} (${hint}): `)).trim().toLowerCase();
    if (answer === '') return fallback;
    if (['y', 'yes', '是'].includes(answer)) return true;
    if (['n', 'no', '否'].includes(answer)) return false;
  }
}

async function main() {
  const options = parseArgs(process.argv.slice(2));
  if (options.help) {
    console.log(HELP);
    return;
  }
  const interactive = stdin.isTTY && !options.yes;
  const rl = interactive ? createInterface({ input: stdin, output: stdout }) : null;
  try {
    const dirName = options.dir ?? (await ask('项目目录名', 'my-plugin', rl));
    if (!DIR_NAME.test(dirName)) throw new Error(`目录名只能包含字母、数字、点、下划线和连字符：${dirName}`);

    const id = await askPluginId(options.id ?? defaultId(dirName), rl);
    const name = options.name ?? (await ask('插件名称', defaultName(dirName), rl));
    const nameZh = options.nameZh ?? (await ask('中文名称', name, rl));
    const pages = options.pages ?? (await askYesNo('生成页面示例', true, rl));

    const target = path.resolve(process.cwd(), dirName);
    if (!(await isEmptyDir(target))) throw new Error(`目录已存在且不为空：${target}`);

    await copyTemplate(target, [
      ['example.hello', id],
      ['Hello Plugin', name],
      ['问好插件', nameZh],
      ['Hello 插件', nameZh],
      ['hello-plugin', id.split('.').pop()],
      ['aicode-plugin-template', packageName(dirName)]
    ]);

    const manifestPath = path.join(target, 'plugin.json');
    const manifest = JSON.parse(await readFile(manifestPath, 'utf8'));
    // 宿主要求 publisher 与插件 ID 的第一段一致。
    manifest.publisher = id.split('.')[0];
    if (!pages) {
      delete manifest.contributes.configPage;
      delete manifest.contributes.uiEntries;
      await rm(path.join(target, 'src', 'pages'), { recursive: true, force: true });
    }
    await writeFile(manifestPath, JSON.stringify(manifest, null, 2) + '\n');

    console.log(`已创建 AiCode 插件项目：${dirName}`);
    console.log(`  插件 ID：${id}`);
    console.log('  下一步：');
    console.log(`    cd ${dirName}`);
    console.log('    npm install');
    console.log('    npm run build');
    console.log('  然后在 AiCode「开发中」里打开该项目的开关。');
  } finally {
    rl?.close();
  }
}

main().catch((error) => {
  console.error(`创建失败：${error.message}`);
  process.exit(1);
});
