#!/usr/bin/env node
/**
 * 构建页面 SDK：
 *   src/aicode           → app/src/main/assets/plugin-ui/aicode.js          宿主桥（IIFE）
 *   src/aicode-ui/global  → app/src/main/assets/plugin-ui/aicode-ui-vue.js    宿主内置组件库（IIFE，挂 window.AicodeUI）
 *   src/aicode-ui/index   → plugins/sdk/dist/ui/index.mjs                    npm 入口 @jieapi/plugin-sdk/ui（ESM，vue external）
 *   src/aicode-ui/ui.css  → app/src/main/assets/plugin-ui/ui.css 与 plugins/sdk/dist/ui/ui.css
 *   src/aicode           → plugins/sdk/types/aicode.d.ts（类型由 tsc 生成）
 *
 * Vue 不打进产物：IIFE 产物引用 window.Vue（/__aicode/vue.global.prod.js），只物化源码实际从 'vue'
 * 导入的名字；ESM 产物保留 `import ... from 'vue'`，由插件构建脚本映射到 window.Vue。
 * app/src/main/assets 下的产物随 APK 发布，必须提交；改源码后重跑本脚本。
 *
 * 用法：node page-sdk/build.mjs                     构建全部产物并生成 aicode.d.ts
 *       node page-sdk/build.mjs --types             只生成 aicode.d.ts
 *       node page-sdk/build.mjs --out-dir <dir>     宿主产物写到指定目录（试构建，不产出 npm 入口与 SDK 类型）
 */

import { build } from 'esbuild';
import { parse, compileScript } from 'vue/compiler-sfc';
import { execFileSync } from 'node:child_process';
import { access, copyFile, cp, mkdir, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const pluginsDir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const repoRoot = path.join(pluginsDir, '..');
const sdkDir = path.join(pluginsDir, 'page-sdk');
const srcDir = path.join(sdkDir, 'src');
const assetDir = path.join(repoRoot, 'app', 'src', 'main', 'assets', 'plugin-ui');
const typesTmp = path.join(sdkDir, '.d.ts-tmp');
const typesOut = path.join(pluginsDir, 'sdk', 'types');
const npmOut = path.join(pluginsDir, 'sdk', 'dist', 'ui');
const uiCss = path.join(srcDir, 'aicode-ui', 'ui.css');

// 用普通标识即可：namespace 已隔离，不以 \0 开头是为了产物里的路径注释不含控制字符。
const VUE_GLOBAL_ID = 'aicode:vue-global';
const BANNER = '/* 由 plugins/page-sdk/src 构建，勿手改；源码改动请重跑 npm --prefix plugins run build:page-sdk */';

async function walk(dir, filter = /\.(ts|vue)$/) {
  const files = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) files.push(...(await walk(full, filter)));
    else if (filter.test(entry.name)) files.push(full);
  }
  return files;
}

async function exists(file) {
  try {
    await access(file);
    return true;
  } catch {
    return false;
  }
}

/** 单文件组件用 Vue 自带的 compiler-sfc 编译，模板内联进 setup，产物不依赖运行时模板编译器。 */
const sfcCache = new Map();

async function compileSfc(file) {
  const cached = sfcCache.get(file);
  if (cached) return cached;
  const source = await readFile(file, 'utf8');
  const { descriptor, errors } = parse(source, { filename: file });
  if (errors.length) throw new Error(`${file}: ${errors[0].message}`);
  const compiled = compileScript(descriptor, { id: path.basename(file, '.vue'), inlineTemplate: true });
  const lang = descriptor.scriptSetup?.lang ?? descriptor.script?.lang;
  const result = {
    contents: compiled.content,
    loader: lang === 'ts' ? 'ts' : 'js',
    resolveDir: path.dirname(file)
  };
  sfcCache.set(file, result);
  return result;
}

function sfcPlugin() {
  return {
    name: 'aicode-sfc',
    setup(b) {
      b.onLoad({ filter: /\.vue$/ }, (args) => compileSfc(args.path));
    }
  };
}

function vueImportNames(source) {
  const names = new Set();
  const pattern = /import\s+(type\s+)?([\w$]+\s*,?\s*)?(?:\{([^}]*)\})?\s*from\s*['"]vue['"]/g;
  for (const match of source.matchAll(pattern)) {
    if (match[1]) continue;
    if (match[2]?.trim()) names.add('default');
    for (const part of (match[3] ?? '').split(',')) {
      const name = part.trim().replace(/^type\s+/, '').split(/\s+as\s+/)[0].trim();
      if (name) names.add(name);
    }
  }
  return names;
}

async function collectVueNames() {
  const names = new Set();
  for (const file of await walk(srcDir)) {
    const source = file.endsWith('.vue') ? (await compileSfc(file)).contents : await readFile(file, 'utf8');
    vueImportNames(source).forEach((name) => names.add(name));
  }
  return [...names].sort();
}

/** `import ... from 'vue'` 全部改读 window.Vue，与 build-pages.mjs 对示例页面的处理一致。 */
function vueGlobalPlugin(names) {
  const lines = [
    'const Vue = window.Vue;',
    'if (!Vue) throw new Error("Aicode page requires /__aicode/vue.global.prod.js");',
    ...names.map((name) => (name === 'default' ? 'export default Vue;' : `export const ${name} = Vue.${name};`))
  ];
  return {
    name: 'aicode-vue-global',
    setup(b) {
      b.onResolve({ filter: /^vue$/ }, () => ({ path: VUE_GLOBAL_ID, namespace: 'vue-global' }));
      b.onLoad({ filter: /.*/, namespace: 'vue-global' }, () => ({ contents: lines.join('\n'), loader: 'js' }));
    }
  };
}

async function bundle(entry, outfile, { vueNames, format = 'iife' } = {}) {
  if (!(await exists(path.join(sdkDir, entry)))) {
    console.log(`${path.relative(repoRoot, outfile)}  跳过：${entry} 不存在`);
    return;
  }
  const esm = format === 'esm';
  await build({
    absWorkingDir: sdkDir,
    entryPoints: [entry],
    outfile,
    bundle: true,
    format,
    platform: 'browser',
    target: ['es2018'],
    charset: 'utf8',
    minify: false,
    legalComments: 'none',
    banner: { js: BANNER },
    logLevel: 'warning',
    ...(esm ? { external: ['vue'] } : {}),
    plugins: [...(esm ? [] : [vueGlobalPlugin(vueNames)]), sfcPlugin()]
  });
  const bytes = (await readFile(outfile)).byteLength;
  console.log(`${path.relative(repoRoot, outfile)}  ${(bytes / 1024).toFixed(1)} KiB`);
}

async function writeUiCss(outDir) {
  await mkdir(outDir, { recursive: true });
  const outfile = path.join(outDir, 'ui.css');
  await copyFile(uiCss, outfile);
  console.log(`${path.relative(repoRoot, outfile)}  已同步`);
}

async function generateTypes() {
  await rm(typesTmp, { recursive: true, force: true });
  execFileSync(
    process.execPath,
    [path.join(pluginsDir, 'node_modules', 'typescript', 'bin', 'tsc'), '-p', path.join(sdkDir, 'tsconfig.types.json')],
    { stdio: 'inherit' }
  );
  const generatedDir = path.join(typesTmp, 'aicode');
  await mkdir(path.join(typesOut, 'aicode'), { recursive: true });
  await cp(generatedDir, path.join(typesOut, 'aicode'), { recursive: true });
  await rm(typesTmp, { recursive: true, force: true });
  // 发布包里没有 tsconfig paths：把指向 host.d.ts / common.d.ts 的别名改回同目录相对路径。
  for (const file of await walk(path.join(typesOut, 'aicode'), /\.d\.ts$/)) {
    const source = await readFile(file, 'utf8');
    const rewritten = source.replaceAll("'@jieapi/plugin-sdk/types/", "'../");
    if (rewritten !== source) await writeFile(file, rewritten);
  }
  const header = await readFile(path.join(srcDir, 'aicode', 'README.d.ts.txt'), 'utf8').catch(() => '');
  await writeFile(path.join(typesOut, 'aicode.d.ts'), `${header}${header ? '\n' : ''}export * from './aicode/index';\n`);
  console.log('plugins/sdk/types/aicode.d.ts 已生成');
}

function outDirFrom(argv) {
  const index = argv.indexOf('--out-dir');
  return index >= 0 && argv[index + 1] ? path.resolve(argv[index + 1]) : null;
}

async function main() {
  const typesOnly = process.argv.includes('--types');
  const customOutDir = outDirFrom(process.argv);
  const outDir = customOutDir ?? assetDir;
  await mkdir(outDir, { recursive: true });
  if (!typesOnly) {
    const vueNames = await collectVueNames();
    await bundle('src/aicode/index.ts', path.join(outDir, 'aicode.js'), { vueNames });
    await bundle('src/aicode-ui/global.ts', path.join(outDir, 'aicode-ui-vue.js'), { vueNames });
    await writeUiCss(outDir);
    if (!customOutDir) {
      await bundle('src/aicode-ui/index.ts', path.join(npmOut, 'index.mjs'), { format: 'esm' });
      await writeUiCss(npmOut);
    }
  }
  if (!customOutDir) await generateTypes();
}

main().catch((error) => {
  console.error(error instanceof Error ? error.message : error);
  process.exit(1);
});
