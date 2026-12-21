<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';
import {
  isWideViewport,
  lockOverlayScroll,
  pushOverlay,
  removeOverlay,
  scheduleOverlaySync,
  trackOverlayMotion,
  unlockOverlayScroll
} from '../overlay';
import type { OverlayRect } from '../overlay';

defineOptions({ name: 'AicodeBottomSheet' });

withDefaults(defineProps<{ title?: string }>(), { title: '' });

const open = defineModel<boolean>({ default: false });

const shown = ref(false);
const closing = ref(false);
const dragging = ref(false);
const offset = ref(0);
const maskOpacity = ref(1);
const sheetRef = ref<HTMLElement | null>(null);
let closeTimer: ReturnType<typeof setTimeout> | null = null;
let drag: { startY: number; lastY: number; lastTime: number; velocity: number; moved: boolean } | null = null;
let bodyLocked = false;

function lockBody() {
  if (bodyLocked) return;
  lockOverlayScroll();
  bodyLocked = true;
}

function unlockBody() {
  if (!bodyLocked) return;
  unlockOverlayScroll();
  bodyLocked = false;
}

function sheetRect(): OverlayRect | null {
  const el = sheetRef.value;
  if (!el) return null;
  const rect = el.getBoundingClientRect();
  const wide = isWideViewport();
  return {
    left: rect.left,
    top: rect.top,
    width: rect.width,
    height: rect.height,
    topRadius: wide ? 16 : 28,
    bottomRadius: wide ? 16 : 0,
    coversBottom: true
  };
}

function requestClose() {
  if (!shown.value || closing.value) return;
  closing.value = true;
  dragging.value = false;
  drag = null;
  const height = sheetRef.value ? sheetRef.value.offsetHeight : window.innerHeight * 0.5;
  offset.value = isWideViewport() ? 0 : height;
  maskOpacity.value = 0;
  scheduleOverlaySync();
  trackOverlayMotion(260);
  closeTimer = setTimeout(() => {
    closeTimer = null;
    shown.value = false;
    closing.value = false;
    offset.value = 0;
    maskOpacity.value = 1;
    unlockBody();
    removeOverlay(requestClose);
    open.value = false;
  }, 220);
}

watch(open, (visible) => {
  if (visible) {
    if (closeTimer) {
      clearTimeout(closeTimer);
      closeTimer = null;
    }
    closing.value = false;
    offset.value = 0;
    maskOpacity.value = 1;
    shown.value = true;
    lockBody();
    pushOverlay(requestClose, sheetRect);
    trackOverlayMotion(300);
  } else if (shown.value && !closing.value) {
    requestClose();
  }
}, { immediate: true });

function startDrag(event: PointerEvent) {
  if (isWideViewport() || !shown.value || closing.value) return;
  if (event.button != null && event.button !== 0) return;
  const target = event.target as Element | null;
  if (target && typeof target.closest === 'function' && target.closest('button')) return;
  drag = {
    startY: event.clientY,
    lastY: event.clientY,
    lastTime: Date.now(),
    velocity: 0,
    moved: false
  };
  dragging.value = true;
  offset.value = 0;
  const currentTarget = event.currentTarget as HTMLElement | null;
  if (currentTarget && currentTarget.setPointerCapture && event.pointerId != null) {
    try {
      currentTarget.setPointerCapture(event.pointerId);
    } catch {
      // 忽略不支持指针捕获的 WebView。
    }
  }
  event.preventDefault();
}

function moveDrag(event: PointerEvent) {
  if (!drag) return;
  const now = Date.now();
  let delta = event.clientY - drag.startY;
  if (Math.abs(delta) > 4) drag.moved = true;
  if (delta < 0) delta = 0;
  offset.value = delta;
  maskOpacity.value = Math.max(0, 1 - Math.max(0, delta) / 280);
  scheduleOverlaySync();
  const elapsed = now - drag.lastTime;
  if (elapsed > 0) {
    const instantaneous = (event.clientY - drag.lastY) / elapsed;
    drag.velocity = drag.velocity * 0.6 + instantaneous * 0.4;
    drag.lastY = event.clientY;
    drag.lastTime = now;
  }
  event.preventDefault();
}

function endDrag() {
  if (!drag) return;
  const wasMoved = drag.moved;
  const velocity = drag.velocity;
  const delta = Math.max(0, offset.value);
  drag = null;
  dragging.value = false;
  if (!wasMoved) {
    requestClose();
    return;
  }
  const height = sheetRef.value ? sheetRef.value.offsetHeight : window.innerHeight * 0.5;
  if (delta > Math.min(140, height * 0.28) || velocity > 0.55) {
    requestClose();
  } else {
    offset.value = 0;
    maskOpacity.value = 1;
    trackOverlayMotion(260);
  }
}

function onMaskClick(event: MouseEvent) {
  if (event.target === event.currentTarget) requestClose();
}

function onGrabberKeydown(event: KeyboardEvent) {
  if (event.key === 'Enter' || event.key === ' ') requestClose();
}

onUnmounted(() => {
  if (closeTimer) clearTimeout(closeTimer);
  unlockBody();
  removeOverlay(requestClose);
});
</script>

<template>
  <div
    v-if="shown"
    class="aicode-sheet-mask"
    role="dialog"
    aria-modal="true"
    @click="onMaskClick"
  >
    <div class="aicode-sheet-scrim" :style="{ opacity: maskOpacity }" />
    <div
      ref="sheetRef"
      :class="'aicode-sheet' + (dragging ? ' aicode-sheet-dragging' : '')"
      :style="{ transform: 'translate3d(0, ' + offset + 'px, 0)' }"
    >
      <div
        class="aicode-sheet-grabber"
        role="button"
        tabindex="0"
        aria-label="下拉关闭"
        @pointerdown="startDrag"
        @pointermove="moveDrag"
        @pointerup="endDrag"
        @pointercancel="endDrag"
        @keydown="onGrabberKeydown"
      >
        <div class="aicode-sheet-handle" />
      </div>
      <div
        class="aicode-sheet-header"
        @pointerdown="startDrag"
        @pointermove="moveDrag"
        @pointerup="endDrag"
        @pointercancel="endDrag"
      >
        <h2 class="aicode-sheet-title">{{ title }}</h2>
        <button class="aicode-icon-button" type="button" aria-label="关闭" @click="requestClose">×</button>
      </div>
      <div class="aicode-sheet-body">
        <slot />
      </div>
    </div>
  </div>
</template>
