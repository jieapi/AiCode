import { onMounted, reactive, ref } from 'vue';

export interface HelloConfig {
  greeting: string;
  enabled: boolean;
  repeat: string;
}

export const DEFAULT_CONFIG: HelloConfig = { greeting: '你好，AiCode', enabled: true, repeat: '1' };
export const REPEAT_OPTIONS = [
  { label: '1 次', value: '1' },
  { label: '2 次', value: '2' },
  { label: '3 次', value: '3' }
];

export const CONFIG_FILE = 'data://config.json';

/** 插件私有配置，卸载时随 data:// 一起清理。 */
export function useConfig() {
  const config = reactive<HelloConfig>({ ...DEFAULT_CONFIG });
  const loaded = ref(false);

  onMounted(async () => {
    try {
      const file = await aicode.fs.read(CONFIG_FILE);
      Object.assign(config, JSON.parse(file.content) as Partial<HelloConfig>);
    } catch {
      // 首次运行没有配置文件，保留默认值。
    } finally {
      loaded.value = true;
    }
  });

  async function save(): Promise<void> {
    await aicode.fs.write(CONFIG_FILE, JSON.stringify(config, null, 2));
  }

  return { config, loaded, save };
}
