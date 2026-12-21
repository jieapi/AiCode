<script setup lang="ts">
import { nextTick, onMounted, onUpdated, ref } from 'vue';
import { ensureMarkdownAssets, highlightCodeBlocks, renderMarkdown, renderMarkdownHtml } from '../markdown';

defineOptions({ name: 'AicodeMarkdown' });

const props = withDefaults(defineProps<{ text?: string }>(), { text: '' });

const root = ref<HTMLElement | null>(null);
/** marked / DOMPurify / highlight 懒加载完成后切换到增强渲染。 */
const enhanced = ref(false);

function highlight() {
  const element = root.value;
  if (!enhanced.value || !element) return;
  highlightCodeBlocks(element);
}

function html(): string {
  const text = String(props.text || '');
  return enhanced.value ? renderMarkdownHtml(text) : renderMarkdown(text);
}

onMounted(() => {
  ensureMarkdownAssets()
    .then(() => {
      enhanced.value = true;
      nextTick(highlight);
    })
    .catch(() => {
      // 资源加载失败时继续使用内置解析器。
    });
});

onUpdated(highlight);
</script>

<template>
  <div ref="root" class="aicode-markdown markdown-body" v-html="html()" />
</template>
