<template>
  <div class="aicode-page">
    <header v-if="showHeader" class="page-header">
      <button class="icon-btn" type="button" aria-label="返回" @click="close">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"
          stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <line x1="19" y1="12" x2="5" y2="12"></line>
          <polyline points="12 19 5 12 12 5"></polyline>
        </svg>
      </button>
      <h1 class="page-title">Hello 插件</h1>
    </header>
    <main class="page-content">
      <router-view />
    </main>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import type { AicodePageContext } from '@jieapi/plugin-sdk/page';

const route = useRoute();
const router = useRouter();

// 插件配置页由宿主提供顶栏，页面不再画 header。
const ctx = ref<AicodePageContext | null>(null);
const showHeader = computed(() => !!ctx.value && ctx.value.pageId !== 'config');

// 配置页的 pageId 固定为 config；其余入口的 pageId 等于清单 uiEntries[].id。
const INITIAL_ROUTES: Record<string, string> = { config: '/config', quick: '/quick', hello: '/hello' };

onMounted(async () => {
  const context = await aicode.context();
  if ('overlayId' in context) return;
  ctx.value = context;
  const initial = INITIAL_ROUTES[context.pageId] ?? '/hello';
  if (route.path !== initial) await router.replace(initial);
});

async function close() {
  await aicode.ui.close();
}
</script>

<style>
* {
  box-sizing: border-box;
}

html,
body {
  margin: 0;
  padding: 0;
}

body {
  background: var(--aicode-page-bg);
  color: var(--aicode-on-surface);
  font-family: var(--aicode-font-sans);
  font-size: calc(14px * var(--aicode-font-scale));
  line-height: 1.5;
  -webkit-text-size-adjust: 100%;
}

.aicode-page {
  display: flex;
  flex-direction: column;
  min-height: 100vh;
}

.page-header {
  position: sticky;
  top: 0;
  z-index: 10;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 6px 6px 4px;
  background: var(--aicode-page-bg);
}

.page-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  padding: 2px 0;
  font-size: calc(22px * var(--aicode-font-scale));
  font-weight: 600;
  line-height: 1.25;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.icon-btn {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  padding: 0;
  border: none;
  border-radius: 22px;
  background: transparent;
  color: var(--aicode-on-surface);
}

.icon-btn:active {
  background: var(--aicode-outline-soft);
}

.icon-btn svg {
  width: 22px;
  height: 22px;
}

.page-content {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
  max-width: 860px;
  margin: 0 auto;
  padding: 8px 16px 24px;
}
</style>
