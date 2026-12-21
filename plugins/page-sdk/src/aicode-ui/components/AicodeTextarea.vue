<script setup lang="ts">
import { useAttrs } from 'vue';
import { useFieldControl } from '../field';

defineOptions({ name: 'AicodeTextarea' });

const props = withDefaults(defineProps<{ placeholder?: string; disabled?: boolean }>(), {
  placeholder: '',
  disabled: false
});

const model = defineModel<string>({ default: '' });

const attrs = useAttrs();
const field = useFieldControl('textarea', attrs, {
  value: () => model.value,
  disabled: () => props.disabled,
  type: () => undefined
});

function onInput(event: Event) {
  model.value = (event.target as HTMLTextAreaElement).value;
}
</script>

<template>
  <textarea
    class="aicode-textarea"
    :id="field?.id"
    :value="model"
    :placeholder="placeholder"
    :disabled="disabled"
    @input="onInput"
  />
</template>
