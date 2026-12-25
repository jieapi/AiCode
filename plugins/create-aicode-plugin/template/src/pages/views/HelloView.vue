<template>
  <aicode-group title="问候语">
    <div class="aicode-info-row">
      <span>当前问候语</span>
      <span>{{ loaded ? config.greeting : '加载中…' }}</span>
    </div>
    <aicode-divider />
    <div class="aicode-info-row">
      <span>启用问候</span>
      <aicode-switch v-model="config.enabled" @update:model-value="save" />
    </div>
  </aicode-group>

  <aicode-group title="操作">
    <div class="card-body">
      <aicode-button variant="primary" :disabled="calling" @click="callEcho">
        {{ calling ? '调用中…' : '调用 echo 工具' }}
      </aicode-button>
      <pre v-if="output" class="output">{{ output }}</pre>
    </div>
  </aicode-group>

  <aicode-group title="弹层">
    <div class="aicode-info-row">
      <span>确认弹窗</span>
      <aicode-button compact @click="dialogOpen = true">打开</aicode-button>
    </div>
    <aicode-divider />
    <div class="aicode-info-row">
      <span>底部弹窗</span>
      <aicode-button compact @click="sheetOpen = true">打开</aicode-button>
    </div>
  </aicode-group>

  <aicode-dialog
    v-model="dialogOpen"
    title="恢复默认问候语"
    confirm-text="恢复"
    @confirm="resetGreeting"
  />
  <aicode-bottom-sheet v-model="sheetOpen" title="重复次数">
    <aicode-segmented v-model="config.repeat" :options="REPEAT_OPTIONS" class="sheet-segmented" />
  </aicode-bottom-sheet>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { DEFAULT_CONFIG, REPEAT_OPTIONS, useConfig } from '../config';

const { config, loaded, save } = useConfig();
const calling = ref(false);
const output = ref('');
const dialogOpen = ref(false);
const sheetOpen = ref(false);

async function resetGreeting() {
  config.greeting = DEFAULT_CONFIG.greeting;
  await save();
  await aicode.toast('已恢复');
}

async function callEcho() {
  calling.value = true;
  output.value = '';
  try {
    const result = await aicode.invoke<{ text: string }>('tools.echo', { text: config.greeting });
    output.value = JSON.stringify(result, null, 2);
  } catch (error) {
    output.value = '调用失败：' + (error as Error).message;
  } finally {
    calling.value = false;
  }
}
</script>

<style scoped>
.card-body {
  display: flex;
  flex-direction: column;
  gap: var(--aicode-space-md);
  padding: 12px 16px;
}

.card-body .aicode-button {
  width: 100%;
}

.output {
  margin: 0;
  padding: 12px;
  border-radius: var(--aicode-radius-md);
  background: var(--aicode-surface-variant);
  color: var(--aicode-on-surface);
  font-family: var(--aicode-font-mono);
  font-size: 12px;
  line-height: 1.5;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.sheet-segmented {
  width: 100%;
}
</style>
