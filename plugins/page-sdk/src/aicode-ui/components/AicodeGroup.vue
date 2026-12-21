<script setup lang="ts">
import { CHEVRON } from '../icons';

defineOptions({ name: 'AicodeGroup' });

const props = withDefaults(defineProps<{ title?: string; collapsible?: boolean }>(), {
  title: '',
  collapsible: false
});

/** 支持 `v-model:expanded`；仅 collapsible 时点击标题切换。 */
const expanded = defineModel<boolean>('expanded', { default: true });

function toggleExpanded() {
  if (props.collapsible) expanded.value = !expanded.value;
}
</script>

<template>
  <div class="aicode-group">
    <button
      v-if="title"
      class="aicode-group-header"
      type="button"
      :data-collapsible="String(collapsible)"
      :data-expanded="collapsible ? String(expanded) : 'true'"
      :aria-expanded="collapsible ? String(expanded) : 'true'"
      @click="toggleExpanded"
    >
      <span>{{ title }}</span>
      <span v-if="collapsible" class="aicode-chevron" v-html="CHEVRON" />
    </button>
    <div class="aicode-card" :hidden="collapsible && !expanded">
      <slot />
    </div>
  </div>
</template>
