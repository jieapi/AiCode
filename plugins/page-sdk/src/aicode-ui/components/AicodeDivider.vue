<script setup lang="ts">
defineOptions({ name: 'AicodeDivider' });

withDefaults(defineProps<{ flat?: boolean }>(), { flat: false });
</script>

<template>
  <div :class="'aicode-divider' + (flat ? ' aicode-divider-flat' : '')" />
</template>
