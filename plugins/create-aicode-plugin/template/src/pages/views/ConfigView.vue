<template>
  <aicode-group title="问候语">
    <aicode-field label="问候语">
      <aicode-input v-model="form.greeting" placeholder="输入一句问候" />
    </aicode-field>
  </aicode-group>

  <aicode-group title="行为">
    <div class="aicode-info-row">
      <span>启用问候</span>
      <aicode-switch v-model="form.enabled" />
    </div>
    <aicode-divider />
    <div class="aicode-info-row">
      <span>重复次数</span>
      <aicode-segmented v-model="form.repeat" :options="REPEAT_OPTIONS" />
    </div>
  </aicode-group>

  <div class="actions">
    <aicode-button variant="primary" :disabled="saving" @click="save">
      {{ saving ? '保存中…' : '保存' }}
    </aicode-button>
    <p v-if="error" class="error">{{ error }}</p>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { CONFIG_FILE, DEFAULT_CONFIG, REPEAT_OPTIONS, type HelloConfig } from '../config';

const form = reactive<HelloConfig>({ ...DEFAULT_CONFIG });
const saving = ref(false);
const error = ref('');

onMounted(async () => {
  try {
    const file = await aicode.fs.read(CONFIG_FILE);
    Object.assign(form, JSON.parse(file.content) as Partial<HelloConfig>);
  } catch {
    // 首次运行没有配置文件，保留默认值。
  }
});

async function save() {
  saving.value = true;
  error.value = '';
  try {
    const config: HelloConfig = { ...form, greeting: form.greeting.trim() || DEFAULT_CONFIG.greeting };
    await aicode.fs.write(CONFIG_FILE, JSON.stringify(config, null, 2));
    await aicode.toast('已保存');
  } catch (e) {
    error.value = '保存失败：' + (e as Error).message;
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.actions {
  display: flex;
  flex-direction: column;
  gap: var(--aicode-space-sm);
  padding: 4px 0 0;
}

.actions .aicode-button {
  width: 100%;
}

.error {
  margin: 0;
  color: var(--aicode-error);
  font-size: calc(13px * var(--aicode-font-scale));
}
</style>
