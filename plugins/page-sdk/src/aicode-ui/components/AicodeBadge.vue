<script setup lang="ts">
defineOptions({ name: 'AicodeBadge' });

withDefaults(defineProps<{ text?: string; kind?: string }>(), { text: '', kind: '' });
</script>

<template>
  <span :class="'aicode-badge' + (kind ? ' aicode-badge-' + kind : '')">{{ text }}</span>
</template>
