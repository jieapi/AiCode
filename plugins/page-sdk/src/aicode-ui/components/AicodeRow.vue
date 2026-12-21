<script setup lang="ts">
import { CHEVRON, ICONS } from '../icons';

defineOptions({ name: 'AicodeRow' });

withDefaults(defineProps<{
  title?: string;
  subtitle?: string;
  badge?: string;
  badgeKind?: string;
  /** `AicodeUI.icons` 中的图标名。 */
  icon?: string;
  chevron?: boolean;
  selectable?: boolean;
  selected?: boolean;
}>(), {
  title: '',
  subtitle: '',
  badge: '',
  badgeKind: '',
  icon: '',
  chevron: true,
  selectable: false,
  selected: false
});

const emit = defineEmits<{ click: [event: MouseEvent] }>();
</script>

<template>
  <button class="aicode-row" type="button" @click="emit('click', $event)">
    <span v-if="selectable" class="aicode-checkbox" :data-checked="String(!!selected)" />
    <span v-if="icon" class="aicode-row-icon" v-html="ICONS[icon] || ICONS.book" />
    <span class="aicode-row-main">
      <span class="aicode-row-title">
        <span class="aicode-row-title-text">{{ title }}</span>
        <span
          v-if="badge"
          :class="'aicode-badge' + (badgeKind ? ' aicode-badge-' + badgeKind : '')"
        >{{ badge }}</span>
      </span>
      <span class="aicode-row-subtitle">{{ subtitle }}</span>
    </span>
    <span v-if="chevron" class="aicode-row-chevron" v-html="CHEVRON" />
  </button>
</template>
