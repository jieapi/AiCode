'use strict';

import { createAicodeBridge } from './bridge';
import type { AicodeBridge, AicodeUI } from './types';

export * from './types';
export type { JsonObject, JsonPrimitive, JsonValue } from '@jieapi/plugin-sdk/types/common';
export type { PluginObservationPayloads } from '@jieapi/plugin-sdk/types/host';

window.aicode = createAicodeBridge();

declare global {
  const aicode: AicodeBridge;
  const AicodeUI: AicodeUI;

  interface Window {
    aicode: AicodeBridge;
    AicodeUI?: AicodeUI;
  }
}
