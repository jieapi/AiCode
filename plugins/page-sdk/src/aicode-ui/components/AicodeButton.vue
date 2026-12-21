<script setup lang="ts">
defineOptions({ name: 'AicodeButton' });

const props = withDefaults(defineProps<{
  /** 同 `aicode-button-{variant}` 的样式变体。 */
  variant?: string;
  compact?: boolean;
  disabled?: boolean;
}>(), {
  variant: '',
  compact: false,
  disabled: false
});

const emit = defineEmits<{ click: [event: MouseEvent] }>();

function onClick(event: MouseEvent) {
  if (!props.disabled) emit('click', event);
}
</script>

<template>
  <button
    :class="'aicode-button' +
      (variant ? ' aicode-button-' + variant : '') +
      (compact ? ' aicode-button-compact' : '')"
    type="button"
    :disabled="disabled"
    @click="onClick"
  >
    <slot />
  </button>
</template>
