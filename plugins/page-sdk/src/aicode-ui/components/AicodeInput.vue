<script setup lang="ts">
import { computed, nextTick, ref, useAttrs, watch } from 'vue';
import { useFieldControl } from '../field';
import { EYE_ICON, EYE_OFF_ICON } from '../icons';

defineOptions({ name: 'AicodeInput', inheritAttrs: false });

const props = withDefaults(defineProps<{ placeholder?: string; disabled?: boolean; type?: string }>(), {
  placeholder: '',
  disabled: false,
  type: 'text'
});

const model = defineModel<string>({ default: '' });

/** 透传到 input 上的额外属性（autocomplete / name / maxlength 等）。 */
const attrs = useAttrs();
const field = useFieldControl('input', attrs, {
  value: () => model.value,
  disabled: () => props.disabled,
  type: () => props.type
});

const inputRef = ref<HTMLInputElement | null>(null);
const passwordVisible = ref(false);
const password = computed(() => props.type === 'password');

watch(() => props.type, () => {
  passwordVisible.value = false;
});

function onInput(event: Event) {
  model.value = (event.target as HTMLInputElement).value;
}

/** 切换密码可见性时保持选区，避免光标跳到末尾。 */
function togglePassword() {
  if (props.disabled) return;
  const input = inputRef.value;
  if (!input) return;
  const focused = document.activeElement === input;
  const start = input.selectionStart;
  const end = input.selectionEnd;
  const direction = input.selectionDirection;
  passwordVisible.value = !passwordVisible.value;
  if (focused) {
    nextTick(() => {
      input.setSelectionRange(start, end, direction ?? undefined);
    });
  }
}
</script>

<template>
  <input
    v-if="!password"
    ref="inputRef"
    class="aicode-input"
    :id="field?.id"
    :type="type"
    :value="model"
    :placeholder="placeholder"
    :disabled="disabled"
    @input="onInput"
    v-bind="attrs"
  >
  <div v-else class="aicode-password-field">
    <input
      ref="inputRef"
      class="aicode-input"
      :id="field?.id"
      :type="passwordVisible ? 'text' : type"
      :value="model"
      :placeholder="placeholder"
      :disabled="disabled"
      @input="onInput"
      v-bind="attrs"
    >
    <button
      class="aicode-password-toggle"
      type="button"
      :disabled="disabled"
      :aria-label="passwordVisible ? 'Hide password' : 'Show password'"
      :aria-pressed="String(passwordVisible)"
      @pointerdown.prevent
      @click="togglePassword"
      v-html="passwordVisible ? EYE_OFF_ICON : EYE_ICON"
    />
  </div>
</template>
