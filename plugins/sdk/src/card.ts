import type { JsonObject, JsonValue } from '../types/common';
import type { DashboardCard } from './index.js';

/** 卡片元素：带 `type` 的 JSON 对象，宿主不认识的字段会被忽略。 */
export type CardNode = JsonObject;

/** 语义色或 `#RRGGBB`。 */
export type CardColor = 'Default' | 'Subtle' | 'Accent' | 'Good' | 'Warning' | 'Attention' | (string & {});

export type CardFontSize = 'Micro' | 'Small' | 'Default' | 'Medium' | 'Large' | 'ExtraLarge' | number;

export type CardSpacing = 'None' | 'Small' | 'Medium' | 'Large';

export type CardAlign = 'left' | 'center' | 'right';

export type CardVAlign = 'top' | 'center' | 'bottom';

export type CardStyle = 'Default' | 'Subtle' | 'Emphasis' | 'Accent' | 'Good' | 'Warning' | 'Attention';

/** 单值、`[纵向, 横向]` 或按边指定的 dp 边距。 */
export type CardEdges = number | [number, number] | { top?: number; right?: number; bottom?: number; left?: number };

export interface CardBaseOptions {
  /** 在 Row 内按比例分享剩余宽度（输出为 `flex`，不占用字重字段 `weight`）。 */
  flex?: number;
  padding?: CardEdges;
  margin?: CardEdges;
  visible?: boolean;
}

export interface CardTextOptions extends CardBaseOptions {
  size?: CardFontSize;
  fontWeight?: 'Lighter' | 'Default' | 'Bolder';
  color?: CardColor;
  subtle?: boolean;
  align?: CardAlign;
  maxLines?: number;
  lineHeight?: number;
  /** 删除线。 */
  strike?: boolean;
}

export interface CardBoxOptions extends CardBaseOptions {
  gap?: number;
  valign?: CardVAlign;
  minHeight?: number;
  maxHeight?: number;
}

export interface CardColumnOptions extends CardBoxOptions {
  /** `auto` 按内容宽度，`stretch` 均分剩余宽度，数字为弹性权重，`widthDp` 为固定宽度。 */
  width?: 'auto' | 'stretch' | number;
  widthDp?: number;
  separator?: boolean;
  align?: CardAlign;
}

export interface CardContainerOptions extends CardBoxOptions {
  style?: CardStyle;
  /** 圆角半径（dp）。 */
  radius?: number;
  /** `false` 不描边，颜色字符串覆盖样式默认边框色。 */
  border?: boolean | string;
  bleed?: boolean;
}

export interface CardIconOptions extends CardBaseOptions {
  /** 图标边长（dp）；非正方形 viewBox 按比例缩放。 */
  size?: number;
  color?: CardColor;
}

export interface CardProgressOptions {
  color?: CardColor;
  trackColor?: string;
  height?: number;
  radius?: number;
  animated?: boolean;
  showPercent?: boolean;
  text?: string;
  textColor?: CardColor;
}

export interface CardButtonOptions extends CardBaseOptions {
  action?: 'openUrl' | 'copy' | 'refresh' | 'submit';
  /** `submit` 的回调键；缺省用 [title]。 */
  id?: string;
  url?: string;
  value?: string;
  icon?: string;
  style?: CardStyle;
  color?: CardColor;
}

export interface CardMetricOptions {
  label?: string;
  value: string;
  unit?: string;
  subText?: string;
  percent?: number;
  color?: CardColor;
  trend?: 'Up' | 'Down' | 'Neutral';
}

export interface CardBadgeOptions {
  icon?: string;
  /** 文字与图标字号（sp）；缺省 11。 */
  size?: number;
  /** `false` 不描边。 */
  border?: boolean;
}

export interface CardInputOptions extends CardBaseOptions {
  label?: string;
  placeholder?: string;
  defaultValue?: string;
  multiline?: boolean;
}

export interface CardBuildOptions {
  /** 收起态内容；缺省由宿主取 `body` 前几项自动生成。 */
  compact?: CardNode;
  /** 展开态 `body` 顶层元素的纵向间距（dp）。 */
  gap?: number;
}

type Props = Record<string, JsonValue | undefined>;

function node(type: string, props: Props): CardNode {
  const out: CardNode = { type };
  for (const [key, value] of Object.entries(props)) {
    if (value !== undefined) out[key] = value;
  }
  return out;
}

function edges(value: CardEdges | undefined): JsonValue | undefined {
  if (value === undefined || typeof value === 'number' || Array.isArray(value)) return value;
  const out: JsonObject = {};
  for (const side of ['top', 'right', 'bottom', 'left'] as const) {
    if (value[side] !== undefined) out[side] = value[side] as number;
  }
  return out;
}

function base(options: CardBaseOptions): Props {
  return {
    flex: options.flex !== undefined && options.flex > 0 ? options.flex : undefined,
    padding: edges(options.padding),
    margin: edges(options.margin),
    visible: options.visible
  };
}

function alignment<T extends string>(value: T | undefined, defaultValue: T): T | undefined {
  return value === undefined || value === defaultValue ? undefined : value;
}

/** Adaptive Card 构建器：每个方法返回一个元素节点，`Card.build` 组装成 handler 的返回值。 */
export const Card = {
  text(text: string, options: CardTextOptions = {}): CardNode {
    return node('TextBlock', {
      text,
      size: options.size,
      weight: options.fontWeight,
      color: options.color,
      isSubtle: options.subtle,
      horizontalAlignment: alignment(options.align, 'left'),
      maxLines: options.maxLines,
      lineHeight: options.lineHeight,
      strike: options.strike,
      ...base(options)
    });
  },

  row(items: CardNode[], options: CardBoxOptions = {}): CardNode {
    return node('Row', {
      items,
      gap: options.gap,
      verticalAlignment: alignment(options.valign, 'center'),
      minHeight: options.minHeight,
      maxHeight: options.maxHeight,
      ...base(options)
    });
  },

  column(items: CardNode[], options: CardColumnOptions = {}): CardNode {
    return node('Column', {
      items,
      width: options.widthDp !== undefined ? `${options.widthDp}dp` : options.width,
      separator: options.separator,
      gap: options.gap,
      verticalContentAlignment: alignment(options.valign, 'top'),
      horizontalAlignment: alignment(options.align, 'left'),
      minHeight: options.minHeight,
      maxHeight: options.maxHeight,
      ...base(options)
    });
  },

  /** 多列并排；[options.align] 控制整组在剩余空间中的水平位置。 */
  columns(items: CardNode[], options: CardBoxOptions & { align?: CardAlign } = {}): CardNode {
    return node('ColumnSet', {
      columns: items,
      gap: options.gap,
      horizontalAlignment: alignment(options.align, 'left'),
      verticalContentAlignment: alignment(options.valign, 'top'),
      minHeight: options.minHeight,
      maxHeight: options.maxHeight,
      ...base(options)
    });
  },

  container(items: CardNode[], options: CardContainerOptions = {}): CardNode {
    return node('Container', {
      items,
      style: options.style,
      cornerRadius: options.radius,
      border: options.border,
      bleed: options.bleed,
      gap: options.gap,
      minHeight: options.minHeight,
      maxHeight: options.maxHeight,
      ...base(options)
    });
  },

  /** 内置图标，名称取 Feather 图标（不区分大小写与连字符）。 */
  icon(name: string, options: CardIconOptions = {}): CardNode {
    return node('Image', {
      icon: name,
      size: options.size,
      color: options.color,
      ...base(options)
    });
  },

  /** 自定义矢量图标：[path] 为 SVG path 的 `d`，填充色跟随 [options.color]。 */
  svg(path: string, options: CardIconOptions & { viewBox?: number | string } = {}): CardNode {
    return node('Image', {
      path,
      viewBox: options.viewBox,
      size: options.size,
      color: options.color,
      ...base(options)
    });
  },

  progress(value: number, options: CardProgressOptions = {}): CardNode {
    return node('ProgressBar', {
      value,
      color: options.color,
      trackColor: options.trackColor,
      height: options.height,
      cornerRadius: options.radius,
      animated: options.animated,
      showPercent: options.showPercent,
      text: options.text,
      textColor: options.textColor
    });
  },

  facts(items: ReadonlyArray<readonly [string, string]>, options: { size?: number; gap?: number } = {}): CardNode {
    return node('FactSet', {
      facts: items.map(([title, value]) => ({ title, value })),
      size: options.size,
      gap: options.gap
    });
  },

  badge(text: string, style: CardStyle = 'Default', options: CardBadgeOptions = {}): CardNode {
    return node('Badge', { text, style, icon: options.icon, size: options.size, border: options.border });
  },

  dot(color: CardColor = 'Good', size?: number): CardNode {
    return node('StatusDot', { color, size });
  },

  divider(spacing: CardSpacing = 'Medium'): CardNode {
    return node('Divider', { spacing });
  },

  /** 固定高度的空白（dp）；缺省取 Small。 */
  spacer(height?: number): CardNode {
    return node('Spacer', { height });
  },

  /** Row 内吃掉剩余宽度，把后面的元素推到行末。 */
  fill(): CardNode {
    return node('Spacer', { flex: 1 });
  },

  button(title: string, options: CardButtonOptions = {}): CardNode {
    return node('ActionButton', {
      title,
      action: options.action,
      id: options.id,
      url: options.url,
      value: options.value,
      icon: options.icon,
      style: options.style,
      color: options.color,
      ...base(options)
    });
  },

  metric(options: CardMetricOptions): CardNode {
    return node('Metric', {
      label: options.label,
      value: options.value,
      unit: options.unit,
      subText: options.subText,
      percent: options.percent,
      color: options.color,
      trend: options.trend
    });
  },

  /** 单行 / 多行文本输入；值随同卡片内 `submit` 按钮以 `formValues[id]` 回到 handler。 */
  input(id: string, options: CardInputOptions = {}): CardNode {
    return node('Input.text', {
      id,
      label: options.label,
      placeholder: options.placeholder,
      defaultValue: options.defaultValue,
      isMultiline: options.multiline,
      ...base(options)
    });
  },

  build(body: CardNode[], options: CardBuildOptions = {}): DashboardCard {
    const card: Record<string, JsonValue | undefined> = {
      type: 'AdaptiveCard',
      version: '1.5',
      gap: options.gap,
      compact: options.compact,
      body
    };
    const out: Record<string, JsonValue> = {};
    for (const [key, value] of Object.entries(card)) {
      if (value !== undefined) out[key] = value;
    }
    return out as unknown as DashboardCard;
  }
};
