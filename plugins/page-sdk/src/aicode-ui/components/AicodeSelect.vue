<script setup lang="ts">
import { useAttrs } from 'vue';
import { useFieldControl } from '../field';
import type { AicodeOption } from '../types';

defineOptions({ name: 'AicodeSelect' });

const props = withDefaults(defineProps<{ options?: AicodeOption[]; disabled?: boolean }>(), {
  options: () => [],
  disabled: false
});

const model = defineModel<string>({ default: '' });

const attrs = useAttrs();
const field = useFieldControl('select', attrs, {
  value: () => model.value,
  disabled: () => props.disabled,
  type: () => undefined
});

function onChange(event: Event) {
  model.value = (event.target as HTMLSelectElement).value;
}
</script>

<template>
  <select
    class="aicode-select"
    :id="field?.id"
    :value="model"
    :disabled="disabled"
    @change="onChange"
  >
    <option v-for="(option, index) in options" :key="index" :value="option.value">{{ option.label }}</option>
  </select>
</template>
