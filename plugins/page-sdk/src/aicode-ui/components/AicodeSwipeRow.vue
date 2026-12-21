<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { TRASH_ICON } from '../icons';

defineOptions({ name: 'AicodeSwipeRow' });

const props = withDefaults(defineProps<{ disabled?: boolean; actionText?: string }>(), {
  disabled: false,
  actionText: '删除'
});

const emit = defineEmits<{ delete: [] }>();

// 与 App 的 SwipeToDeleteRow 一致：露出 112、按钮 104。
const SWIPE_REVEAL = 112;

const offset = ref(0);
const transition = ref('none');
let startX = 0;
let startY = 0;
let startOffset = 0;
let horizontal = false;
let settleTimer: ReturnType<typeof setTimeout> | null = null;
let deleteTimer: ReturnType<typeof setTimeout> | null = null;

const progress = computed(() => Math.min(1, Math.max(0, -offset.value / SWIPE_REVEAL)));

function clamp(value: number) {
  return Math.max(-SWIPE_REVEAL * 1.15, Math.min(0, value));
}

function animateTo(target: number, spec: string) {
  transition.value = spec;
  offset.value = target;
  if (settleTimer) clearTimeout(settleTimer);
  settleTimer = setTimeout(() => {
    transition.value = 'none';
    settleTimer = null;
  }, 320);
}

function close() {
  animateTo(0, 'transform 0.2s cubic-bezier(0.2, 0, 0, 1)');
}

function onTouchStart(event: TouchEvent) {
  if (props.disabled || !event.touches.length) return;
  startX = event.touches[0].clientX;
  startY = event.touches[0].clientY;
  startOffset = offset.value;
  horizontal = false;
  transition.value = 'none';
}

function onTouchMove(event: TouchEvent) {
  if (props.disabled || !event.touches.length) return;
  const touch = event.touches[0];
  const dx = touch.clientX - startX;
  const dy = touch.clientY - startY;
  if (!horizontal) {
    if (Math.abs(dx) < 6 || Math.abs(dx) <= Math.abs(dy)) return;
    horizontal = dx < 0 || startOffset < 0;
    if (!horizontal) return;
  }
  event.preventDefault();
  offset.value = clamp(startOffset + dx);
}

function onTouchEnd() {
  if (!horizontal) return;
  horizontal = false;
  if (offset.value < -SWIPE_REVEAL / 2) {
    // 展开带一点点回弹，对齐 App 的 spring(DampingRatioLowBouncy)。
    animateTo(-SWIPE_REVEAL, 'transform 0.28s cubic-bezier(0.34, 1.4, 0.64, 1)');
  } else {
    animateTo(0, 'transform 0.2s cubic-bezier(0.2, 0, 0, 1)');
  }
}

function onClickCapture(event: MouseEvent) {
  if (offset.value < -10) {
    event.stopPropagation();
    event.preventDefault();
    close();
  }
}

function onDeleteClick() {
  if (props.disabled) return;
  transition.value = 'transform 0.18s ease-out';
  offset.value = 0;
  if (deleteTimer) clearTimeout(deleteTimer);
  deleteTimer = setTimeout(() => {
    deleteTimer = null;
    emit('delete');
  }, 180);
}

watch(() => props.disabled, (disabled) => {
  if (disabled && offset.value !== 0) {
    transition.value = 'none';
    offset.value = 0;
  }
});

onUnmounted(() => {
  if (settleTimer) clearTimeout(settleTimer);
  if (deleteTimer) clearTimeout(deleteTimer);
});
</script>

<template>
  <div class="aicode-swipe-row">
    <button
      v-if="!disabled"
      class="aicode-swipe-action"
      type="button"
      :aria-label="actionText"
      :style="{
        opacity: String(Math.min(1, progress * 1.2)),
        transform: 'scale(' + (0.4 + 0.6 * progress) + ', ' + (0.7 + 0.3 * progress) + ')'
      }"
      @click="onDeleteClick"
    >
      <span class="aicode-swipe-icon" v-html="TRASH_ICON" />
      <span>{{ actionText }}</span>
    </button>
    <div
      class="aicode-swipe-content"
      :style="{
        transform: offset ? 'translateX(' + offset + 'px)' : '',
        transition: transition
      }"
      @clickCapture="onClickCapture"
      @touchstart="onTouchStart"
      @touchmove="onTouchMove"
      @touchend="onTouchEnd"
      @touchcancel="onTouchEnd"
    >
      <slot />
    </div>
  </div>
</template>
