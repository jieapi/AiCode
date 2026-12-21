import {
  definePlugin,
  type DashboardArgs,
  type DashboardCard,
  type JsonValue,
  type PluginArgs,
  type PluginHandler
} from '@jieapi/plugin-sdk';

// 占位数字：会话还没有任何调用记录（或宿主未提供聚合）时整体启用，有记录即全部用真实值。
const PLACEHOLDER = {
  input: 27_016_301,
  cached: 214_897_664,
  output: 429_209,
  contextUsed: 754_342,
  contextLimit: 922_000,
  calls: 45,
  turns: 3,
  durationMs: 335_600,
  ttfbMs: 16_000,
  tps: 1279
};

interface UsageContext {
  totalInputTokens?: unknown;
  totalCachedTokens?: unknown;
  totalOutputTokens?: unknown;
  contextUsedTokens?: unknown;
  contextLimitTokens?: unknown;
  callCount?: unknown;
  modelDurationMillis?: unknown;
  avgTtfbMillis?: unknown;
  outputTokensPerSecond?: unknown;
  userTurnCount?: unknown;
}

interface Usage {
  input: number;
  cached: number;
  output: number;
  contextUsed: number;
  contextLimit: number;
  calls: number;
  turns: number;
  durationMs: number;
  ttfbMs: number;
  tps: number;
}

// 进程内状态：快照次数跨调用保留，用来演示 submit 回调。
let snapshots = 0;

function num(value: unknown): number {
  const n = Number(value);
  return Number.isFinite(n) ? n : 0;
}

function usageOf(raw: UsageContext | undefined): Usage {
  const ctx = raw ?? {};
  const real = num(ctx.callCount) > 0;
  const pick = (value: unknown, fallback: number): number => (real ? num(value) : fallback);
  return {
    input: pick(ctx.totalInputTokens, PLACEHOLDER.input),
    cached: pick(ctx.totalCachedTokens, PLACEHOLDER.cached),
    output: pick(ctx.totalOutputTokens, PLACEHOLDER.output),
    contextUsed: pick(ctx.contextUsedTokens, PLACEHOLDER.contextUsed),
    contextLimit: pick(ctx.contextLimitTokens, PLACEHOLDER.contextLimit),
    calls: Math.round(pick(ctx.callCount, PLACEHOLDER.calls)),
    turns: Math.round(pick(ctx.userTurnCount, PLACEHOLDER.turns)),
    durationMs: pick(ctx.modelDurationMillis, PLACEHOLDER.durationMs),
    ttfbMs: pick(ctx.avgTtfbMillis, PLACEHOLDER.ttfbMs),
    tps: pick(ctx.outputTokensPerSecond, PLACEHOLDER.tps)
  };
}

function fmtInt(n: number): string {
  return Math.round(n).toLocaleString('en-US');
}

function fmtSec(ms: number): string {
  return `${(ms / 1000).toFixed(1)}s`;
}

function percent(part: number, whole: number): number | null {
  return whole > 0 ? Math.min(100, (part / whole) * 100) : null;
}

/** 正方容器配大圆角即圆形淡底，内嵌图标。 */
function roundIcon(icon: string): JsonValue {
  return {
    type: 'Container',
    style: 'Accent',
    cornerRadius: 14,
    padding: 5,
    items: [{ type: 'Image', icon, size: 16, color: 'Accent' }]
  };
}

function text(value: string, size: number | string, weight?: string, subtle = false): JsonValue {
  return {
    type: 'TextBlock',
    text: value,
    size,
    ...(weight ? { weight } : {}),
    ...(subtle ? { isSubtle: true } : {})
  };
}

function header(u: Usage): JsonValue {
  return {
    type: 'Row',
    verticalAlignment: 'Center',
    items: [
      roundIcon('database'),
      {
        type: 'Column',
        items: [text('Token 用量', 'Large', 'Bolder'), text('本会话累计', 'Small', undefined, true)]
      },
      text(fmtInt(u.input + u.output), 24, 'Bolder')
    ]
  };
}

function group(icon: string, title: string, trailing: string, ...items: JsonValue[]): JsonValue {
  return {
    type: 'Container',
    style: 'Emphasis',
    cornerRadius: 12,
    padding: 12,
    gap: 8,
    items: [
      {
        type: 'Row',
        items: [
          { type: 'Image', icon, size: 14, color: 'Subtle' },
          { type: 'TextBlock', text: title, size: 'Small', isSubtle: true, weight: 1 },
          text(trailing, 'Small', 'Bolder')
        ]
      },
      ...items
    ]
  };
}

function facts(size: number, items: Array<[string, string]>): JsonValue {
  return { type: 'FactSet', size, facts: items.map(([title, value]) => ({ title, value })) };
}

function gap(height: number): JsonValue {
  return { type: 'Spacer', height };
}

function usageCard(raw: UsageContext | undefined, placement: 'panel' | 'sheet'): DashboardCard {
  const u = usageOf(raw);
  const ctxPct = percent(u.contextUsed, u.contextLimit);
  const cachePct = percent(u.cached, u.input);
  const body: JsonValue[] = [
    header(u),
    gap(8),
    group(
      'clock',
      '上下文用量',
      ctxPct === null ? fmtInt(u.contextUsed) : `${fmtInt(u.contextUsed)} / ${fmtInt(u.contextLimit)} · ${ctxPct.toFixed(0)}%`,
      { type: 'ProgressBar', value: ctxPct ?? 0, color: 'Good', height: 6 }
    ),
    gap(4),
    group(
      'database',
      '缓存',
      cachePct === null ? '-' : `${cachePct.toFixed(1)}%`,
      { type: 'ProgressBar', value: cachePct ?? 0, color: 'Accent', height: 6 },
      facts(13, [
        ['未缓存输入', fmtInt(Math.max(0, u.input - u.cached))],
        ['缓存读取', fmtInt(u.cached)],
        ['输出', fmtInt(u.output)]
      ])
    ),
    gap(4),
    group(
      'bar-chart',
      '会话统计',
      `${u.turns} 轮 ${u.calls} 步`,
      facts(13, [
        ['调用次数', String(u.calls)],
        ['模型用时', fmtSec(u.durationMs)],
        ['首 token 平均（TTFT）', fmtSec(u.ttfbMs)],
        ['输出速度（TPS）', `${fmtInt(u.tps)} tok/s`]
      ])
    ),
    gap(8),
    {
      type: 'Row',
      items: [
        ...(placement === 'panel' ? [{ type: 'ActionButton', title: '刷新', action: 'refresh', style: 'Subtle' } as JsonValue] : []),
        { type: 'Spacer', weight: 1 } as JsonValue,
        { type: 'ActionButton', title: '记一次快照', action: 'submit', id: 'snapshot', style: 'Accent' } as JsonValue
      ]
    },
    {
      type: 'TextBlock',
      text: snapshots > 0 ? `已记 ${snapshots} 次快照，最近一次：${lastSnapshot}` : '',
      size: 'Small',
      isSubtle: true,
      visible: snapshots > 0
    }
  ];
  return {
    type: 'AdaptiveCard',
    version: '1.5',
    compact: {
      type: 'Row',
      items: [
        { type: 'StatusDot', color: 'Good' },
        text(`上下文 ${ctxPct === null ? '-' : `${ctxPct.toFixed(0)}%`}`, 'Small', 'Bolder'),
        text(`缓存 ${cachePct === null ? '-' : `${cachePct.toFixed(1)}%`}`, 'Small', undefined, true),
        text(`↓ ${fmtInt(u.output)}`, 'Small', undefined, true)
      ]
    },
    body
  };
}

let lastSnapshot = '';

function snapshot(u: Usage): void {
  snapshots += 1;
  lastSnapshot = `${u.calls} 次调用，累计 ${fmtInt(u.input + u.output)} tokens`;
}

/** `contributes.dashboards` 的 handler：render 给面板内容，action 处理卡片内 submit。 */
const renderSession = ((raw: PluginArgs): DashboardCard => {
  const args = raw as unknown as DashboardArgs;
  const ctx = args.context as unknown as UsageContext | undefined;
  if (args.kind === 'action' && String(args.action?.id) === 'snapshot') snapshot(usageOf(ctx));
  return usageCard(ctx, 'panel');
}) satisfies PluginHandler;

/** `chat.input.toolbar` 入口：首次点击渲染用量详情，卡片内 submit 带 `kind=action` 再次进入同一 handler。 */
const openTool = ((raw: PluginArgs): DashboardCard => {
  const args = raw as PluginArgs & { kind?: unknown; action?: { id?: unknown }; context?: unknown };
  const ctx = args.context as UsageContext | undefined;
  if (args.kind === 'action' && String(args.action?.id) === 'snapshot') snapshot(usageOf(ctx));
  return usageCard(ctx, 'sheet');
}) satisfies PluginHandler;

const handlers = {
  'dashboard.render': renderSession,
  'dashboard.tool': openTool
} satisfies Record<string, PluginHandler>;

definePlugin({ handlers });
