import { createApp } from 'vue';
import { AicodeUI } from '@jieapi/plugin-sdk/ui';
import '@jieapi/plugin-sdk/ui.css';
import App from './servers.vue';

const app = createApp(App);
app.use(AicodeUI);
app.mount('#app');
