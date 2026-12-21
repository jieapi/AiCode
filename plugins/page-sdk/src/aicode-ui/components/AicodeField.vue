<script setup lang="ts">
import { provideField } from '../field';

defineOptions({ name: 'AicodeField' });

withDefaults(defineProps<{ label?: string }>(), { label: '' });

/** 挂到 provide 上的字段状态，由内部的 AicodeInput / AicodeTextarea / AicodeSelect 写入。 */
const field = provideField();
</script>

<template>
  <div
    :class="field.outlined ? 'aicode-outlined-field aicode-text-field' : 'aicode-field'"
    :data-label="String(!!label)"
    :data-filled="String(field.filled)"
    :data-disabled="String(field.disabled)"
    :data-multiline="String(field.multiline)"
    :data-password="String(field.password)"
  >
    <label
      v-if="label"
      :class="field.outlined ? 'aicode-field-label' : undefined"
      :for="field.outlined ? field.id : undefined"
    >{{ label }}</label>
    <slot />
    <fieldset v-if="field.outlined" class="aicode-field-outline" aria-hidden="true">
      <legend v-if="label"><span>{{ label }}</span></legend>
    </fieldset>
  </div>
</template>
