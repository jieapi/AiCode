<template>
  <aicode-group title="问候语">
    <div class="aicode-info-row">
      <span>当前问候语</span>
      <span>{{ loaded ? config.greeting : '加载中…' }}</span>
    </div>
    <aicode-divider />
    <div class="card-body">
      <aicode-button variant="primary" :disabled="calling" @click="callEcho">
        {{ calling ? '调用中…' : '调用 echo 工具' }}
      </aicode-button>
      <pre v-if="output" class="output">{{ output }}</pre>
    </div>
  </aicode-group>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { useConfig } from '../config';

const { config, loaded } = useConfig();
const calling = ref(false);
const output = ref('');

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
</style>
