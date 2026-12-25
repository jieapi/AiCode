// AiCode 插件页面开发服务器：以 Vite 开发模式托管插件项目的 src/pages，供宿主 WebView 加载并热更新。
// 用法：node page-dev-server.mjs <项目目录> <首选端口>
// 监听成功后只在 stdout 打印一行 AICODE_PAGE_DEV_PORT=<端口>，其余日志走 stderr。
import { createRequire } from 'node:module';
import { readdirSync, readFileSync } from 'node:fs';
import path from 'node:path';

const [, , projectDirArg, preferredPortArg] = process.argv;
if (!projectDirArg || !/^\d+$/.test(preferredPortArg || '')) {
  console.error('用法: node page-dev-server.mjs <项目目录> <首选端口>');
  process.exit(1);
}

const projectDir = path.resolve(projectDirArg);
const preferredPort = Number(preferredPortArg);
const MAX_PORT_ATTEMPTS = 20;
const HOST = '127.0.0.1';
const VUE_GLOBAL_ID = '\0aicode-vue-global';

const projectRequire = createRequire(path.join(projectDir, 'package.json'));

/**
 * 页面 HTML 是否加载宿主的 `/__aicode/vue.global.prod.js`：
 * 是则用 window.Vue（存量插件写法）；否则 Vue 由页面产物自行打包，开发模式也如此。
 */
function pagesUseGlobalVue() {
  const stack = [path.join(projectDir, 'src/pages')];
  while (stack.length > 0) {
    const current = stack.pop();
    let entries;
    try {
      entries = readdirSync(current, { withFileTypes: true });
    } catch {
      continue;
    }
    for (const entry of entries) {
      if (entry.isDirectory()) {
        if (entry.name !== 'node_modules') stack.push(path.join(current, entry.name));
      } else if (entry.isFile() && entry.name.endsWith('.html')) {
        if (readFileSync(path.join(current, entry.name), 'utf8').includes('vue.global.prod.js')) {
          return true;
        }
      }
    }
  }
  return false;
}

const useGlobalVue = pagesUseGlobalVue();

function resolveFromProject(name) {
  try {
    return projectRequire.resolve(name);
  } catch (error) {
    console.error(
      `无法从项目 node_modules 解析 ${name}（${error?.message || error}），` +
        '请在插件项目目录执行 npm install'
    );
    process.exit(1);
  }
}

// 优先定位 package.json exports 里的 ESM 入口（Vite 的 CJS 入口不导出 createServer）。
function resolveEsmEntry(name) {
  const fallback = resolveFromProject(name);
  try {
    const pkgPath = projectRequire.resolve(`${name}/package.json`);
    const pkg = JSON.parse(readFileSync(pkgPath, 'utf8'));
    const target = pkg.exports?.['.']?.import;
    const file = typeof target === 'string' ? target : target?.default;
    if (!file) return fallback;
    return path.join(path.dirname(pkgPath), file);
  } catch {
    return fallback;
  }
}

const { createServer } = await import(resolveEsmEntry('vite'));
const { default: vue } = await import(resolveEsmEntry('@vitejs/plugin-vue'));

function vueExportNames() {
  // vue 包没有 "type": "module"，ESM 入口无法被 Node 直接加载，改走 CJS 入口读导出名。
  const vueExports = projectRequire(resolveFromProject('vue'));
  return Object.keys(vueExports).filter(
    (name) => name !== 'default' && /^[A-Za-z_$][\w$]*$/.test(name)
  );
}

// 存量页面（HTML 加载了宿主 vue.global.prod.js）：页面运行时使用宿主注入的 window.Vue，
// 不把 Vue 打进模块图。开发模式下页面改用项目依赖里的开发版 Vue（见 vueDevGlobalPlugin），
// 它提供 __VUE_HMR_RUNTIME__，单文件组件才能热更新。
function vueGlobalPlugin(names) {
  return {
    name: 'aicode-vue-global',
    enforce: 'pre',
    resolveId(source) {
      if (source === 'vue') return VUE_GLOBAL_ID;
      return null;
    },
    load(id) {
      if (id !== VUE_GLOBAL_ID) return null;
      return [
        'const Vue = window.Vue;',
        'if (!Vue) throw new Error("Aicode page requires /__aicode/vue.global.prod.js");',
        'export default Vue;',
        ...names.map((name) => `export const ${name} = Vue.${name};`)
      ].join('\n');
    }
  };
}

const VUE_DEV_PATH = '/__aicode-dev/vue.global.js';

// 把页面里的正式版 Vue 换成开发版；路径避开 /__aicode/，该前缀由宿主拦截，不会到达这里。
function vueDevGlobalPlugin() {
  return {
    name: 'aicode-vue-dev-global',
    configureServer(server) {
      server.middlewares.use(VUE_DEV_PATH, (_req, res) => {
        const vueDevFile = path.join(
          path.dirname(projectRequire.resolve('vue/package.json')),
          'dist/vue.global.js'
        );
        res.setHeader('Content-Type', 'application/javascript; charset=utf-8');
        res.setHeader('Cache-Control', 'no-store');
        res.end(readFileSync(vueDevFile));
      });
    },
    transformIndexHtml(html) {
      return html.replace('/__aicode/vue.global.prod.js', VUE_DEV_PATH);
    }
  };
}

async function listenOn(port) {
  // 打包 Vue 的页面直接让 Vite 从项目依赖解析 vue；只有存量页面才注入全局 Vue 映射。
  const plugins = useGlobalVue ? [vueGlobalPlugin(vueExportNames()), vueDevGlobalPlugin(), vue()] : [vue()];
  const server = await createServer({
    configFile: false,
    root: path.join(projectDir, 'src/pages'),
    base: './',
    publicDir: false,
    logLevel: 'error',
    server: {
      host: HOST,
      port,
      strictPort: true,
      hmr: { host: HOST, port }
    },
    plugins
  });
  try {
    await server.listen();
  } catch (error) {
    await server.close();
    throw error;
  }
  return server;
}

let server = null;
let port = preferredPort;
for (let attempt = 0; attempt < MAX_PORT_ATTEMPTS; attempt += 1) {
  try {
    server = await listenOn(port);
    break;
  } catch (error) {
    if (error?.code === 'EADDRINUSE') {
      port += 1;
      continue;
    }
    console.error(`页面开发服务器启动失败: ${error?.message || error}`);
    process.exit(1);
  }
}
if (!server) {
  console.error(
    `页面开发服务器启动失败: 端口 ${preferredPort}-${port} 均被占用`
  );
  process.exit(1);
}

process.stdout.write(`AICODE_PAGE_DEV_PORT=${port}\n`);

let closing = false;
async function shutdown() {
  if (closing) return;
  closing = true;
  try {
    await server.close();
  } catch {
  }
  process.exit(0);
}
process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);
