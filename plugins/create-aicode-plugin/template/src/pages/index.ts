import { createApp } from 'vue';
import { createRouter, createWebHashHistory } from 'vue-router';
import { AicodeUI } from '@jieapi/plugin-sdk/ui';
import '@jieapi/plugin-sdk/ui.css';
import App from './index.vue';
import HelloView from './views/HelloView.vue';
import ConfigView from './views/ConfigView.vue';
import QuickView from './views/QuickView.vue';

// hash 路由：createWebHistory 的路径会被 WebView 主框架导航拦截。
const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/', redirect: '/hello' },
    { path: '/hello', component: HelloView },
    { path: '/config', component: ConfigView },
    { path: '/quick', component: QuickView },
    { path: '/:pathMatch(.*)*', redirect: '/hello' }
  ]
});

createApp(App).use(AicodeUI).use(router).mount('#app');
