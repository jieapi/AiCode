/**
 * 宿主内置 `/__aicode/aicode-ui-vue.js` 的入口：把组件库挂到 window.AicodeUI，
 * 供尚未改为从 `@jieapi/plugin-sdk/ui` 导入的存量插件页面使用。
 */
import { AicodeUI } from './index';

window.AicodeUI = AicodeUI;
