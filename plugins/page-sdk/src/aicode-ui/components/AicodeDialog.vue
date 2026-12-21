<script lang="ts">
// 每个弹窗实例一个标题 id，供 aria-labelledby / aria-describedby 引用。
let nextDialogId = 0;
</script>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, useAttrs, useSlots, watch } from 'vue';
import {
  lockOverlayScroll,
  overlayStack,
  pushOverlay,
  removeOverlay,
  scheduleOverlaySync,
  trackOverlayMotion,
  unlockOverlayScroll
} from '../overlay';
import type { OverlayRect } from '../overlay';

defineOptions({ name: 'AicodeDialog', inheritAttrs: false });

const props = withDefaults(defineProps<{
  title?: string;
  message?: string;
  confirmText?: string;
  cancelText?: string;
  confirmDisabled?: boolean;
}>(), {
  title: '',
  message: '',
  confirmText: '确定',
  cancelText: '取消',
  confirmDisabled: false
});

const open = defineModel<boolean>({ default: false });
const emit = defineEmits<{ confirm: []; cancel: [] }>();

/** 透传到遮罩层上的额外属性（data-* / class 等）。 */
const attrs = useAttrs();
const slots = useSlots();
/** 有默认 slot 时按表单弹窗布局渲染正文。 */
const form = computed(() => !!slots.default);

const dialogRef = ref<HTMLElement | null>(null);
const titleId = 'aicode-dialog-title-' + ++nextDialogId;
const messageId = titleId + '-message';
let previousFocus: HTMLElement | null = null;
let bodyLocked = false;
let resizeObserver: ResizeObserver | null = null;

function close() {
  open.value = false;
}

function cancel() {
  emit('cancel');
  close();
}

function confirm() {
  if (props.confirmDisabled) return;
  emit('confirm');
  close();
}

function dialogRect(): OverlayRect | null {
  const el = dialogRef.value;
  if (!el) return null;
  const rect = el.getBoundingClientRect();
  return {
    left: rect.left,
    top: rect.top,
    width: rect.width,
    height: rect.height,
    topRadius: 28,
    bottomRadius: 28,
    coversBottom: false
  };
}

function release() {
  if (resizeObserver) {
    resizeObserver.disconnect();
    resizeObserver = null;
  }
  if (bodyLocked) {
    unlockOverlayScroll();
    bodyLocked = false;
  }
  removeOverlay(cancel);
  const dialog = dialogRef.value;
  const active = document.activeElement;
  if (dialog && active && dialog.contains(active)) {
    (active as HTMLElement).blur();
    if (previousFocus && previousFocus.isConnected) previousFocus.focus({ preventScroll: true });
  }
  previousFocus = null;
}

watch(open, (visible) => {
  if (!visible) {
    release();
    return;
  }
  previousFocus = document.activeElement as HTMLElement | null;
  lockOverlayScroll();
  bodyLocked = true;
  pushOverlay(cancel, dialogRect);
  nextTick(() => {
    const dialog = dialogRef.value;
    if (!open.value || !dialog) return;
    if (window.ResizeObserver) {
      resizeObserver = new ResizeObserver(scheduleOverlaySync);
      resizeObserver.observe(dialog);
    }
    const target = (dialog.querySelector('[autofocus]:not(:disabled)') || dialog) as HTMLElement;
    target.focus({ preventScroll: true });
    scheduleOverlaySync();
    trackOverlayMotion(180);
  });
}, { immediate: true });

onBeforeUnmount(release);

/** 只在自己是栈顶弹层时处理：Escape 关闭，Tab 焦点在弹层内循环。 */
function onKeydown(event: KeyboardEvent) {
  const top = overlayStack[overlayStack.length - 1];
  if (!top || top.close !== cancel) return;
  if (event.key === 'Escape') {
    event.preventDefault();
    event.stopPropagation();
    cancel();
  } else if (event.key === 'Tab') {
    const dialog = dialogRef.value;
    if (!dialog) return;
    const focusable = dialog.querySelectorAll<HTMLElement>(
      'button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), a[href], [tabindex="0"]'
    );
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (event.shiftKey && (document.activeElement === first || document.activeElement === dialog)) {
      event.preventDefault();
      last?.focus();
    } else if (!event.shiftKey && (document.activeElement === last || document.activeElement === dialog)) {
      event.preventDefault();
      first?.focus();
    }
  }
}

function onMaskClick(event: MouseEvent) {
  if (event.target === event.currentTarget) cancel();
}
</script>

<template>
  <Teleport v-if="open" to="body">
    <div class="aicode-dialog-mask" @click="onMaskClick" @keydown="onKeydown" v-bind="attrs">
      <div
        ref="dialogRef"
        :class="'aicode-dialog' + (form ? ' aicode-dialog-form' : '')"
        role="dialog"
        aria-modal="true"
        :aria-labelledby="title ? titleId : undefined"
        :aria-describedby="message ? messageId : undefined"
        tabindex="-1"
      >
        <h2 v-if="title" :id="titleId" class="aicode-dialog-title">{{ title }}</h2>
        <div v-if="message || form" class="aicode-dialog-body">
          <p v-if="message" :id="messageId" class="aicode-dialog-message">{{ message }}</p>
          <slot v-if="form" />
        </div>
        <div class="aicode-dialog-actions">
          <button class="aicode-dialog-button" type="button" @click="cancel">{{ cancelText }}</button>
          <button
            class="aicode-dialog-button"
            type="button"
            :disabled="confirmDisabled"
            @click="confirm"
          >{{ confirmText }}</button>
        </div>
      </div>
    </div>
  </Teleport>
</template>
