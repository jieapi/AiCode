<script setup lang="ts">
defineOptions({ name: 'AicodeInfoRow' });

withDefaults(defineProps<{ label?: string; value?: string }>(), { label: '', value: '' });
</script>

<template>
  <div class="aicode-info-row">
    <span>{{ label }}</span>
    <span>{{ value }}</span>
  </div>
</template>
