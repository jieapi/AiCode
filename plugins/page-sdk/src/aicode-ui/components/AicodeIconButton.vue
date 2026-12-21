<script setup lang="ts">
defineOptions({ name: 'AicodeIconButton' });

withDefaults(defineProps<{
  /** 无障碍标签，同时用于 title。 */
  label?: string;
}>(), { label: '' });

const emit = defineEmits<{ click: [event: MouseEvent] }>();
</script>

<template>
  <button class="aicode-icon-button" type="button" :aria-label="label" @click="emit('click', $event)">
    <slot />
  </button>
</template>
