/**
 * Markdown 渲染：先提供不依赖外部资源的内置解析器（同步），挂载后再懒加载
 * marked / DOMPurify / highlight 切换到增强模式；主题切换时同步刷新两套主题 CSS。
 */

export interface MarkdownGlobals {
  hljs?: { highlightElement(element: HTMLElement): void };
  marked?: { parse(text: string, options: { gfm: boolean; breaks: boolean }): string };
  DOMPurify?: { sanitize(html: string, config: { ADD_ATTR: string[] }): string };
}

const markdownAssetState = {
  ready: false,
  loading: null as Promise<void> | null,
  themeLink: null as HTMLLinkElement | null,
  highlightLink: null as HTMLLinkElement | null
};

function escapeHtml(value: unknown): string {
  const entities: Record<string, string> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  return String(value == null ? '' : value).replace(/[&<>"']/g, (ch) => entities[ch]);
}

function inlineMarkdown(text: string): string {
  let escaped = escapeHtml(text);
  escaped = escaped.replace(/`([^`]+)`/g, '<code>$1</code>');
  escaped = escaped.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
  return escaped;
}

/** 内置 Markdown 解析器：支持 ``` 代码块、# 标题、-/* 无序、`1.` 有序、`code`、**bold**。 */
export function renderMarkdown(text: string): string {
  const lines = String(text || '').replace(/\r\n/g, '\n').split('\n');
  const html: string[] = [];
  let inCode = false;
  let codeLines: string[] = [];
  let listType: 'ul' | 'ol' | null = null;

  function closeList() {
    if (listType) {
      html.push('</' + listType + '>');
      listType = null;
    }
  }

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (/^```/.test(line)) {
      if (inCode) {
        html.push('<pre><code>' + escapeHtml(codeLines.join('\n')) + '</code></pre>');
        codeLines = [];
        inCode = false;
      } else {
        closeList();
        inCode = true;
      }
      continue;
    }
    if (inCode) {
      codeLines.push(line);
      continue;
    }
    if (!line.trim()) {
      closeList();
      continue;
    }
    const heading = /^(#{1,6})\s+(.*)$/.exec(line);
    if (heading) {
      closeList();
      const level = heading[1].length;
      html.push('<h' + level + '>' + inlineMarkdown(heading[2]) + '</h' + level + '>');
      continue;
    }
    const unordered = /^[-*]\s+(.*)$/.exec(line);
    if (unordered) {
      if (listType !== 'ul') {
        closeList();
        html.push('<ul>');
        listType = 'ul';
      }
      html.push('<li>' + inlineMarkdown(unordered[1]) + '</li>');
      continue;
    }
    const ordered = /^\d+\.\s+(.*)$/.exec(line);
    if (ordered) {
      if (listType !== 'ol') {
        closeList();
        html.push('<ol>');
        listType = 'ol';
      }
      html.push('<li>' + inlineMarkdown(ordered[1]) + '</li>');
      continue;
    }
    closeList();
    html.push('<p>' + inlineMarkdown(line) + '</p>');
  }

  closeList();
  if (inCode) {
    html.push('<pre><code>' + escapeHtml(codeLines.join('\n')) + '</code></pre>');
  }
  return html.join('');
}

function loadScript(src: string): Promise<void> {
  return new Promise((resolve, reject) => {
    const script = document.createElement('script');
    script.src = src;
    script.onload = () => { resolve(); };
    script.onerror = () => { reject(new Error('failed to load ' + src)); };
    document.head.appendChild(script);
  });
}

function ensureMarkdownThemeLinks() {
  if (markdownAssetState.themeLink) return;
  markdownAssetState.themeLink = document.createElement('link');
  markdownAssetState.themeLink.rel = 'stylesheet';
  markdownAssetState.themeLink.id = 'aicode-markdown-theme';
  document.head.appendChild(markdownAssetState.themeLink);
  markdownAssetState.highlightLink = document.createElement('link');
  markdownAssetState.highlightLink.rel = 'stylesheet';
  markdownAssetState.highlightLink.id = 'aicode-highlight-theme';
  document.head.appendChild(markdownAssetState.highlightLink);
}

function markdownThemeIsDark(): boolean {
  const value = getComputedStyle(document.documentElement)
    .getPropertyValue('--aicode-page-bg')
    .trim();
  const match = /^#([0-9a-fA-F]{6})$/.exec(value);
  if (!match) return false;
  const rgb = parseInt(match[1], 16);
  const r = (rgb >> 16) & 255;
  const g = (rgb >> 8) & 255;
  const b = rgb & 255;
  return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255 < 0.5;
}

function applyMarkdownTheme() {
  const { themeLink, highlightLink } = markdownAssetState;
  if (!themeLink || !highlightLink) return;
  const dark = markdownThemeIsDark();
  const markdown = '/__aicode/markdown/' +
    (dark ? 'github-markdown-dark.css' : 'github-markdown-light.css');
  const highlight = '/__aicode/markdown/' +
    (dark ? 'highlight-github-dark.min.css' : 'highlight-github.min.css');
  if (themeLink.getAttribute('href') !== markdown) {
    themeLink.href = markdown;
  }
  if (highlightLink.getAttribute('href') !== highlight) {
    highlightLink.href = highlight;
  }
}

export function ensureMarkdownAssets(): Promise<void> {
  ensureMarkdownThemeLinks();
  applyMarkdownTheme();
  if (markdownAssetState.ready) return Promise.resolve();
  if (markdownAssetState.loading) return markdownAssetState.loading;
  markdownAssetState.loading = Promise.all([
    loadScript('/__aicode/markdown/marked.min.js'),
    loadScript('/__aicode/markdown/purify.min.js'),
    loadScript('/__aicode/markdown/highlight.min.js')
  ]).then(() => {
    markdownAssetState.ready = true;
  }).catch((error) => {
    markdownAssetState.loading = null;
    throw error;
  });
  return markdownAssetState.loading;
}

/** 增强模式：marked + DOMPurify 可用时优先使用，失败或未就绪时退回内置解析器。 */
export function renderMarkdownHtml(text: string): string {
  const globals = window as unknown as MarkdownGlobals;
  if (globals.marked && globals.DOMPurify) {
    try {
      const raw = globals.marked.parse(text, { gfm: true, breaks: false });
      return globals.DOMPurify.sanitize(raw, { ADD_ATTR: ['align', 'target'] });
    } catch {
      // 解析失败时退回内置解析器。
    }
  }
  return renderMarkdown(text);
}

/** 对已渲染容器里的代码块执行 highlight.js；单个代码块失败不影响其余。 */
export function highlightCodeBlocks(root: HTMLElement): void {
  const globals = window as unknown as MarkdownGlobals;
  if (!globals.hljs) return;
  Array.prototype.forEach.call(root.querySelectorAll('pre code'), (element: Element) => {
    try {
      globals.hljs!.highlightElement(element as HTMLElement);
    } catch {
      // 忽略单个代码块的高亮失败。
    }
  });
}

window.addEventListener('aicode:theme', applyMarkdownTheme);
