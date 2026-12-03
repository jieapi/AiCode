import {
  definePlugin,
  type PluginArgs,
  type PluginHandler,
  type UiActionResult
} from '@jieapi/plugin-sdk';

interface SelectionArgs extends PluginArgs {
  selection?: unknown;
  lineStart?: unknown;
  lineEnd?: unknown;
  startColumn?: unknown;
  endColumn?: unknown;
  selectionTruncated?: unknown;
}

function transform(rawArgs: PluginArgs, mode: 'upper' | 'lower'): UiActionResult {
  const args = rawArgs as SelectionArgs;
  if (args.selectionTruncated === true) {
    return { message: '选区过大，请缩小范围后重试' };
  }
  const selection = typeof args.selection === 'string' ? args.selection : '';
  if (!selection) return { message: '请先选中文本' };

  const startLine = Number(args.lineStart);
  const startColumn = Number(args.startColumn);
  const endLine = Number(args.lineEnd);
  const endColumn = Number(args.endColumn);
  if (![startLine, startColumn, endLine, endColumn].every((value) => Number.isInteger(value) && value >= 1)) {
    return {
      message: '缺少选区范围: ' + JSON.stringify({
        startLine,
        endLine,
        startColumn,
        endColumn,
        selectionLength: selection.length
      })
    };
  }

  return {
    message: mode === 'upper' ? '已转为大写' : '已转为小写',
    edits: [{
      startLine,
      startColumn,
      endLine,
      endColumn,
      newText: mode === 'upper' ? selection.toUpperCase() : selection.toLowerCase()
    }]
  };
}

interface DocumentArgs extends PluginArgs {
  documentText?: unknown;
  documentTruncated?: unknown;
  lineCount?: unknown;
}

function formatJson(rawArgs: PluginArgs): UiActionResult {
  const args = rawArgs as DocumentArgs;
  if (args.documentTruncated === true) {
    return { message: '文件超过 1 MiB，暂不支持整体格式化' };
  }
  const documentText = typeof args.documentText === 'string' ? args.documentText : '';
  if (!documentText) return { message: '没有可格式化的内容' };
  const lineCount = Number(args.lineCount);
  const lines = documentText.split('\n');
  if (!Number.isInteger(lineCount) || lineCount !== lines.length) {
    return { message: '文档行数不一致，请重试' };
  }
  try {
    const formatted = JSON.stringify(JSON.parse(documentText), null, 2);
    const trailingNewline = documentText.endsWith('\n') ? '\n' : '';
    const newText = formatted + trailingNewline;
    if (newText.length > 1024 * 1024) {
      return { message: '格式化结果超过 1 MiB，暂不支持' };
    }
    return {
      message: '已格式化整个文件，保存后生效',
      edits: [{
        startLine: 1,
        startColumn: 1,
        endLine: lines.length,
        endColumn: lines[lines.length - 1].length + 1,
        newText
      }]
    };
  } catch {
    return { message: '当前文件不是合法 JSON' };
  }
}

const handlers = {
  'editor.upper': async (args: PluginArgs): Promise<UiActionResult> => transform(args, 'upper'),
  'editor.lower': async (args: PluginArgs): Promise<UiActionResult> => transform(args, 'lower'),
  'editor.formatJson': async (args: PluginArgs): Promise<UiActionResult> => formatJson(args)
} satisfies Record<string, PluginHandler>;

definePlugin({ handlers });