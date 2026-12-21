<script setup lang="ts">
defineOptions({ name: 'AicodeEmpty' });

withDefaults(defineProps<{ text?: string }>(), { text: '' });
</script>

<template>
  <div class="aicode-empty">{{ text }}</div>
</template>
