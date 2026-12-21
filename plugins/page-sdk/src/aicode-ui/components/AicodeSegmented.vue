<script setup lang="ts">
import { computed } from 'vue';
import type { AicodeOption } from '../types';

defineOptions({ name: 'AicodeSegmented' });

const props = withDefaults(defineProps<{ options?: AicodeOption[]; disabled?: boolean }>(), {
  options: () => [],
  disabled: false
});

const model = defineModel<string>({ default: '' });

/** 最后一个与当前值相等的选项决定滑块位置；都不等时停在第一项。 */
const selectedIndex = computed(() => {
  let index = 0;
  props.options.forEach((option, i) => {
    if (option.value === model.value) index = i;
  });
  return index;
});

function select(value: string) {
  if (!props.disabled) model.value = value;
}
</script>

<template>
  <div :class="'aicode-segmented' + (disabled ? ' aicode-segmented-disabled' : '')">
    <span
      v-if="options.length"
      class="aicode-segmented-thumb"
      :style="{
        width: 'calc((100% - 6px) / ' + options.length + ')',
        transform: 'translateX(' + (selectedIndex * 100) + '%)'
      }"
    />
    <button
      v-for="(option, index) in options"
      :key="index"
      class="aicode-segment"
      type="button"
      role="tab"
      :aria-selected="String(model === option.value)"
      :aria-pressed="String(model === option.value)"
      :disabled="disabled"
      @click="select(option.value)"
    >{{ option.label }}</button>
  </div>
</template>
