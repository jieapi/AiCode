import {
  Card,
  definePlugin,
  type CardNode,
  type DashboardArgs,
  type DashboardCard,
  type PluginArgs,
  type PluginHandler
} from '@jieapi/plugin-sdk';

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
let lastSnapshot = '';

function num(value: unknown): number {
  const n = Number(value);
  return Number.isFinite(n) ? n : 0;
}

/** 会话还没有调用记录时各项都是 0，不填充示例数字。 */
function usageOf(raw: UsageContext | undefined): Usage {
  const ctx = raw ?? {};
  return {
    input: num(ctx.totalInputTokens),
    cached: num(ctx.totalCachedTokens),
    output: num(ctx.totalOutputTokens),
    contextUsed: num(ctx.contextUsedTokens),
    contextLimit: num(ctx.contextLimitTokens),
    calls: Math.round(num(ctx.callCount)),
    turns: Math.round(num(ctx.userTurnCount)),
    durationMs: num(ctx.modelDurationMillis),
    ttfbMs: num(ctx.avgTtfbMillis),
    tps: num(ctx.outputTokensPerSecond)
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

/** 图标 + 标题 + 副标题 + 右侧大数字；收起态不显示，只用于展开后的首行。 */
function header(u: Usage): CardNode {
  const badge = Card.container([Card.icon('database', { size: 18, color: 'Accent' })], {
    style: 'Accent',
    radius: 14,
    padding: 5,
    border: false
  });
  return Card.row(
    [
      badge,
      Card.column([Card.text('Token 用量', { size: 18, fontWeight: 'Bolder' }), Card.text('本会话累计', { size: 12, subtle: true })], {
        flex: 1,
        gap: 2
      }),
      Card.text(fmtInt(u.input + u.output), { size: 28, fontWeight: 'Bolder' })
    ],
    { gap: 10 }
  );
}

/** 分组卡片：图标 + 标题 + 右侧摘要，下面是分隔线与任意内容。 */
function group(icon: string, title: string, trailing: string, ...items: CardNode[]): CardNode {
  return Card.container(
    [
      Card.row(
        [
          Card.icon(icon, { size: 14, color: 'Subtle' }),
          Card.text(title, { size: 14, subtle: true, flex: 1 }),
          Card.text(trailing, { size: 14, fontWeight: 'Bolder' })
        ],
        { gap: 6 }
      ),
      Card.divider('None'),
      ...items
    ],
    { style: 'Emphasis', radius: 12, padding: 12, gap: 8, border: false }
  );
}

function usageCard(raw: UsageContext | undefined, placement: 'panel' | 'sheet'): DashboardCard {
  const u = usageOf(raw);
  const ctxPct = percent(u.contextUsed, u.contextLimit);
  const cachePct = percent(u.cached, u.input);
  const body: CardNode[] = [
    header(u),
    group(
      'clock',
      '上下文用量',
      ctxPct === null ? fmtInt(u.contextUsed) : `${fmtInt(u.contextUsed)} / ${fmtInt(u.contextLimit)} · ${ctxPct.toFixed(0)}%`,
      Card.progress(ctxPct ?? 0, { color: 'Good', height: 6 })
    ),
    group(
      'database',
      '缓存',
      cachePct === null ? '-' : `${cachePct.toFixed(1)}%`,
      Card.progress(cachePct ?? 0, { color: 'Accent', height: 6 }),
      Card.facts([
        ['未缓存输入', fmtInt(Math.max(0, u.input - u.cached))],
        ['缓存读取', fmtInt(u.cached)],
        ['输出', fmtInt(u.output)]
      ], { size: 13 })
    ),
    group(
      'bar-chart',
      '会话统计',
      `${u.turns} 轮 ${u.calls} 步`,
      Card.facts([
        ['调用次数', String(u.calls)],
        ['模型用时', fmtSec(u.durationMs)],
        ['首 token 平均（TTFT）', fmtSec(u.ttfbMs)],
        ['输出速度（TPS）', `${fmtInt(u.tps)} tok/s`]
      ], { size: 13 })
    ),
    Card.row(
      [
        ...(placement === 'panel' ? [Card.button('刷新', { action: 'refresh', style: 'Subtle' })] : []),
        Card.fill(),
        Card.button('记一次快照', { action: 'submit', id: 'snapshot', style: 'Accent' })
      ],
      { gap: 8 }
    ),
    Card.text(snapshots > 0 ? `已记 ${snapshots} 次快照，最近一次：${lastSnapshot}` : '', {
      size: 12,
      subtle: true,
      visible: snapshots > 0
    })
  ];
  const compact = Card.row([
    Card.dot('Good'),
    Card.text(`上下文 ${ctxPct === null ? '-' : `${ctxPct.toFixed(0)}%`}`, { size: 12, fontWeight: 'Bolder' }),
    Card.text(`缓存 ${cachePct === null ? '-' : `${cachePct.toFixed(1)}%`}`, { size: 12, subtle: true }),
    Card.text(`↓ ${fmtInt(u.output)}`, { size: 12, subtle: true })
  ]);
  return Card.build(body, { compact, gap: 10 });
}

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
