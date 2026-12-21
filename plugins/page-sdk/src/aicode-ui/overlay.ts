/**
 * 弹窗类组件（AicodeBottomSheet / AicodeDialog）共用的返回键栈与背景图挖洞同步。
 * 后打开的弹层先消费宿主返回键；WebView 内部弹层挡不住宿主绘制在最上层的背景图，
 * 所以把最上层弹层的矩形上报给宿主（window.aicode.ui.setOverlay）在背景图上挖洞。
 */
import type { OverlayRect as BridgeOverlayRect } from '../aicode/types';

/** 上报给宿主的弹层矩形；圆角与是否贴底在这里总是有值。 */
export interface OverlayRect extends BridgeOverlayRect {
  topRadius: number;
  bottomRadius: number;
  coversBottom: boolean;
}

interface OverlayEntry {
  close: () => void;
  rect: (() => OverlayRect | null) | null;
}

const overlayStack: OverlayEntry[] = [];
let overlayBackWired = false;
let overlayRequest: Promise<unknown> = Promise.resolve();
let lastOverlaySignature = '';
let overlaySyncScheduled = false;
let overlayScrollLocks = 0;
let overlayBodyOverflow = '';

function overlayBridge() {
  // 页面未加载 aicode.js 时没有桥，弹层仍可用，只是不接返回键、不挖背景图。
  const aicode = window.aicode;
  if (!aicode || !aicode.ui) return undefined;
  return aicode.ui;
}

function lockOverlayScroll() {
  if (overlayScrollLocks === 0) {
    overlayBodyOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
  }
  overlayScrollLocks++;
}

function unlockOverlayScroll() {
  overlayScrollLocks--;
  if (overlayScrollLocks === 0) document.body.style.overflow = overlayBodyOverflow;
}

function topOverlayRect(): OverlayRect | null {
  for (let i = overlayStack.length - 1; i >= 0; i--) {
    const provider = overlayStack[i].rect;
    if (!provider) continue;
    const rect = provider();
    if (rect && rect.width > 0 && rect.height > 0) return rect;
  }
  return null;
}

function syncOverlayBackground() {
  const active = overlayStack.length > 0;
  const rect = active ? topOverlayRect() : null;
  const signature = active
    ? (rect
      ? [Math.round(rect.left), Math.round(rect.top), Math.round(rect.width),
        Math.round(rect.height), Math.round(rect.topRadius), Math.round(rect.bottomRadius)].join(',')
      : 'no-rect')
    : 'off';
  if (signature === lastOverlaySignature) return;
  const bridge = overlayBridge();
  if (!bridge || typeof bridge.setOverlay !== 'function') return;
  lastOverlaySignature = signature;
  overlayRequest = overlayRequest
    .then(() => bridge.setOverlay(active, rect ?? undefined))
    .catch(() => {
      lastOverlaySignature = '';
    });
}

export function scheduleOverlaySync() {
  if (overlaySyncScheduled) return;
  overlaySyncScheduled = true;
  requestAnimationFrame(() => {
    overlaySyncScheduled = false;
    syncOverlayBackground();
  });
}

/** 弹层滑入/滑出/回弹时矩形在动，短时间内持续跟随，避免背景图短暂叠到弹层上。 */
export function trackOverlayMotion(duration: number) {
  const until = Date.now() + duration;
  setTimeout(function tick() {
    syncOverlayBackground();
    if (overlayStack.length && Date.now() < until) setTimeout(tick, 30);
  }, 16);
}

window.addEventListener('resize', () => {
  if (overlayStack.length) scheduleOverlaySync();
});

function ensureOverlayBack() {
  const bridge = overlayBridge();
  if (overlayBackWired || !bridge || typeof bridge.onBack !== 'function') return;
  overlayBackWired = true;
  bridge.onBack(() => {
    const top = overlayStack[overlayStack.length - 1];
    if (!top) return false;
    top.close();
    return true;
  });
}

export function pushOverlay(close: () => void, rectProvider?: (() => OverlayRect | null) | null) {
  ensureOverlayBack();
  for (let i = 0; i < overlayStack.length; i++) {
    if (overlayStack[i].close === close) return;
  }
  overlayStack.push({ close, rect: rectProvider || null });
  scheduleOverlaySync();
}

export function removeOverlay(close: () => void) {
  for (let i = overlayStack.length - 1; i >= 0; i--) {
    if (overlayStack[i].close === close) {
      overlayStack.splice(i, 1);
      break;
    }
  }
  scheduleOverlaySync();
}

export function isWideViewport(): boolean {
  return window.innerWidth >= 600;
}

export { lockOverlayScroll, unlockOverlayScroll, overlayStack };
