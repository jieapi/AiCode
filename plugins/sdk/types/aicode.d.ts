/**
 * AiCode 插件页面宿主桥类型声明。
 *
 * 与宿主资源 `/__aicode/aicode.js` 对应：页面加载该脚本后，`window.aicode` 即为本文件描述的
 * 桥对象。本文件只含类型，没有运行时代码；通过 `@jieapi/plugin-sdk/page` 引入后生效。
 *
 * 由 `plugins/page-sdk/src/aicode` 的 TypeScript 源码生成（`npm --prefix plugins run build:page-sdk`），
 * 不要手改；字段说明随源码中的 JSDoc 维护。
 *
 * 宿主请求返回 Promise；失败时 reject 一个带 `code` 与 `message` 的 Error，见
 * {@link AicodeError}。文档：/advanced/plugin/ui-pages
 */

export * from './aicode/index';
