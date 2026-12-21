<script setup lang="ts">
defineOptions({ name: 'AicodeSwitch' });

const props = withDefaults(defineProps<{ disabled?: boolean }>(), { disabled: false });

const model = defineModel<boolean>({ default: false });

function toggle() {
  if (!props.disabled) model.value = !model.value;
}
</script>

<template>
  <button
    class="aicode-switch"
    type="button"
    role="switch"
    :aria-checked="String(!!model)"
    :disabled="disabled"
    @click="toggle"
  >
    <span class="aicode-switch-thumb" />
  </button>
</template>
