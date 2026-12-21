import type { AicodeBridge, AicodeUI } from './types';
export * from './types';
export type { JsonObject, JsonPrimitive, JsonValue } from '../common';
export type { PluginObservationPayloads } from '../host';
declare global {
    const aicode: AicodeBridge;
    const AicodeUI: AicodeUI;
    interface Window {
        aicode: AicodeBridge;
        AicodeUI?: AicodeUI;
    }
}
