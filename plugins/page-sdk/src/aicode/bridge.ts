import type {
  AicodeBridge,
  AicodeError,
  AicodeEvent,
  FsChangeEvent,
  FsOptions,
  FsWatchOptions,
  ModelReadResult,
  OverlayCreateOptions,
  OverlayMessage,
  OverlayRect,
  ProviderModelMetadata,
  ProviderRegisterOptions,
  ShizukuTransferFile,
} from './types';

/** 宿主回传的 `{ ok, data | error }` 响应体。 */
interface BridgeResponse {
  ok?: boolean;
  data?: unknown;
  error?: { code?: string; message?: string };
}

/** 等待宿主回传的调用；用方法签名让不同结果类型的 resolve / reject 共存于同一张表。 */
interface PendingCall {
  resolve(value: unknown): void;
  reject(error: unknown): void;
}

type FsChangeHandler = (event: FsChangeEvent) => void;

/** 事件处理器按最窄的 payload 类型存放，使任意泛型参数的处理器都能进入同一张表。 */
type AnyEventHandler = (event: AicodeEvent<never>) => void;

const MODEL_METADATA_KEYS: (keyof ProviderModelMetadata)[] = [
  'contextTokens', 'displayName', 'inputTokens', 'outputTokens',
  'supportsTools', 'supportsVision', 'supportsReasoning',
  'supportsCustomTemperature', 'supportsImageOutput', 'modelType',
  'reasoningLevels', 'reasoningCanDisable', 'reasoningBudgetMin',
  'reasoningBudgetMax', 'reasoningDefaultLevel',
  'inputCostUsdPerM', 'outputCostUsdPerM', 'cacheReadCostUsdPerM', 'cacheWriteCostUsdPerM'
];

export function createAicodeBridge(): AicodeBridge {
  const pending: { [id: string]: PendingCall } = {};
  let nextId = 1;

  // 页面内返回处理器栈：后注册的优先执行，返回 true 的处理器消费本次返回。
  const backHandlers: (() => boolean)[] = [];
  const eventHandlers: AnyEventHandler[] = [];
  const overlayHandlers: ((message: OverlayMessage) => void)[] = [];

  // 宿主推送到浮层页面的消息：状态、点击/拖拽反馈都走这里。
  window.__aicodeOverlayMessage = (payload) => {
    let message: OverlayMessage;
    try {
      message = payload ? JSON.parse(payload) : null;
    } catch (e) {
      return;
    }
    overlayHandlers.slice().forEach((handler) => {
      try {
        handler(message);
      } catch (e) {
        console.error('aicode: overlay handler failed', e);
      }
    });
  };

  // 宿主推送插件事件：payload 是 JSON 字符串，形如 { name, payload }。
  window.__aicodeEvent = (payload) => {
    let event: AicodeEvent<never>;
    try {
      event = payload ? JSON.parse(payload) : null;
    } catch (e) {
      return;
    }
    eventHandlers.slice().forEach((handler) => {
      try {
        handler(event);
      } catch (e) {
        console.error('aicode: event handler failed', e);
      }
    });
  };

  // 宿主返回键派发入口：页面注册的处理器同步返回 true 表示已消费，宿主不再退出插件页。
  window.__aicodeBack = () => {
    const snapshot = backHandlers.slice();
    for (let i = snapshot.length - 1; i >= 0; i--) {
      try {
        if (snapshot[i]() === true) return true;
      } catch (e) {
        console.error('aicode: back handler failed', e);
      }
    }
    return false;
  };

  window.__aicodeResolve = (id, payload) => {
    const entry = pending[id];
    if (!entry) return;
    delete pending[id];

    let data: BridgeResponse | null;
    try {
      data = payload ? JSON.parse(payload) : null;
    } catch (e) {
      entry.reject(new Error('invalid bridge response'));
      return;
    }

    if (data && data.ok) {
      entry.resolve(data.data === undefined ? null : data.data);
      return;
    }

    const error: AicodeError = Object.assign(
      new Error((data && data.error && data.error.message) || 'aicode error'),
      { code: (data && data.error && data.error.code) || 'INTERNAL' }
    );
    entry.reject(error);
  };

  const call = async <T>(method: string, params?: object): Promise<T> => {
    const bridge = window.__aicodeBridge;
    if (!bridge) throw new Error('aicode bridge unavailable');

    const id = String(nextId++);
    return new Promise<T>((resolve, reject) => {
      pending[id] = { resolve: resolve, reject: reject };
      try {
        bridge.postMessage(JSON.stringify({ id: id, method: method, params: params || {} }));
      } catch (e) {
        delete pending[id];
        reject(e);
      }
    });
  };

  const fileParams = (path: string, options?: FsOptions): { path: string; contextKey?: string; channel?: string } => {
    const params: { path: string; contextKey?: string; channel?: string } = { path: String(path) };
    if (options && options.contextKey != null) params.contextKey = String(options.contextKey);
    if (options && options.channel != null) params.channel = String(options.channel);
    return params;
  };

  // 带重载签名的成员只能用函数声明实现；箭头函数无法表达两个重载。
  function closeOverlay(overlayId: string): Promise<{ ok: boolean }>;
  function closeOverlay(): Promise<null>;
  function closeOverlay(overlayId?: string): Promise<{ ok: boolean } | null> {
    const params: { overlayId?: string } = {};
    if (overlayId != null) params.overlayId = String(overlayId);
    return call('overlay.close', params);
  }

  return {
    context: () => call('context'),
    toast: (message) => call('toast', { message: String(message) }),
    // App 进程前后台状态；用于插件决定是否显示或隐藏浮层。
    app: {
      isForeground: () => call('app.isForeground'),
      info: () => call('app.info')
    },
    // 在对话内显示可关闭提示条；options.action = { label, handler } 时点击会回调插件进程。
    tip: (options) => call('tip', options || {}),
    // 通过 Shizuku 在 Android 系统执行命令；需插件声明范围且使用者已单独授权。
    shizuku: {
      exec: (command, options) => {
        const params: {
          command: string;
          timeout?: number;
          push?: { path: string; name?: string }[];
          pull?: { path: string; name?: string }[];
        } = { command: String(command) };
        if (options && options.timeout != null) params.timeout = Number(options.timeout);
        const normalize = (list: ShizukuTransferFile[] | undefined) =>
          list?.map((item) => ({
            path: String(item.path),
            ...(item.name != null ? { name: String(item.name) } : {})
          }));
        if (options && options.push != null) params.push = normalize(options.push);
        if (options && options.pull != null) params.pull = normalize(options.pull);
        return call('shizuku.exec', params);
      }
    },
    ui: {
      close: () => call('ui.close'),
      // 用系统浏览器打开 http/https 链接。
      openUrl: (url) => call('ui.openUrl', { url: String(url) }),
      // 用系统对应 App 打开文件；APK 走系统安装器。
      pickFile: (options) => {
        const params: { multiple?: boolean; mimeTypes?: string[] } = {};
        if (options && options.multiple != null) params.multiple = !!options.multiple;
        if (options && options.mimeTypes != null) {
          params.mimeTypes = Array.isArray(options.mimeTypes) ? options.mimeTypes.map((item) => String(item)) : [];
        }
        return call('ui.pickFile', params);
      },
      openFile: (path, options) => {
        const params: { path: string; name?: string; mimeType?: string; channel?: string } = { path: String(path) };
        if (options && options.name != null) params.name = String(options.name);
        if (options && options.mimeType != null) params.mimeType = String(options.mimeType);
        if (options && options.channel != null) params.channel = String(options.channel);
        return call('ui.openFile', params);
      },
      // 页面内全屏弹层开关：打开时宿主按矩形在全局背景图上挖洞，关闭后恢复。
      setOverlay: (visible, rect) => {
        const params: { visible: boolean; rect?: OverlayRect } = { visible: visible !== false };
        if (params.visible && rect) {
          params.rect = {
            left: Number(rect.left) || 0,
            top: Number(rect.top) || 0,
            width: Number(rect.width) || 0,
            height: Number(rect.height) || 0,
            topRadius: Number(rect.topRadius) || 0,
            bottomRadius: Number(rect.bottomRadius) || 0,
            coversBottom: rect.coversBottom === true
          };
        }
        return call('ui.overlay', params);
      },
      // 注册页面内返回：系统返回手势 / 返回键先交给它，返回 true 时宿主不退出插件页。
      // 返回的 Promise 解析为注销函数，便于弹窗等临时界面关闭后移除处理器。
      onBack: (handler) => {
        if (typeof handler !== 'function') return Promise.resolve(() => {});
        backHandlers.push(handler);
        return Promise.resolve(() => {
          const index = backHandlers.indexOf(handler);
          if (index >= 0) backHandlers.splice(index, 1);
        });
      }
    },
    // 宿主状态事件是变更通知；页面首次显示或恢复时仍应查询当前状态。
    events: {
      on: (handler) => {
        if (typeof handler !== 'function') return () => {};
        eventHandlers.push(handler);
        return () => {
          const index = eventHandlers.indexOf(handler);
          if (index >= 0) eventHandlers.splice(index, 1);
        };
      }
    },
    // 宿主托管的系统浮层；普通页面可创建/关闭，浮层页面可读自身信息并接收消息。
    overlay: {
      create: (options) => {
        const params: OverlayCreateOptions = options || {};
        if (params.surface != null) params.surface = String(params.surface);
        return call('overlay.create', params);
      },
      update: (overlayId, options) =>
        call('overlay.update', Object.assign(options || {}, { overlayId: String(overlayId) })),
      close: closeOverlay,
      self: () => call('overlay.self'),
      // 浮层页面上报拖拽区域，坐标单位为 CSS 像素。
      setDragRegion: (rect) =>
        call('overlay.setDragRegion', {
          left: Number(rect && rect.left) || 0,
          top: Number(rect && rect.top) || 0,
          width: Number(rect && rect.width) || 0,
          height: Number(rect && rect.height) || 0
        }),
      moveBy: (dx, dy) => call('overlay.moveBy', { dx: Number(dx) || 0, dy: Number(dy) || 0 }),
      // 浮层页面调整自身尺寸，单位为 CSS 像素（dp）。
      resize: (width, height, options) => {
        const params: { width: number; height: number; animate?: boolean; x?: number; y?: number } = {
          width: Number(width) || 0,
          height: Number(height) || 0
        };
        if (options) {
          params.animate = options.animate === true;
          if (options.x != null) params.x = Number(options.x);
          if (options.y != null) params.y = Number(options.y);
        }
        return call('overlay.resize', params);
      },
      // 浮层页面设置可见性策略：always / foreground / background。
      setVisibilityPolicy: (policy) =>
        call('overlay.setVisibilityPolicy', { policy: String(policy) }),
      // 浮层页面接收宿主消息（状态、click、dragStart、dragEnd、longPress、snap）。
      onMessage: (handler) => {
        if (typeof handler !== 'function') return () => {};
        overlayHandlers.push(handler);
        return () => {
          const index = overlayHandlers.indexOf(handler);
          if (index >= 0) overlayHandlers.splice(index, 1);
        };
      },
      // 浮层页面把交互或状态回传给插件进程；需要插件实现 overlay.message handler。
      postMessage: (payload) =>
        call('overlay.postMessage', { payload: payload === undefined ? null : payload })
    },
    // 调用同一插件的常驻进程 handler，返回 handler 的 result；不支持跨插件调用。
    invoke: (handler, args) => call('plugin.invoke', { handler: String(handler), args: args || {} }),
    // 在当前工作区执行一次性 Shell 命令，返回 { output, exitCode, truncated }。
    // 适合环境检测等短命令，不适合常驻进程。
    bash: (command, options) => {
      const params: { command: string; timeout?: number; channel?: string } = { command: String(command) };
      if (options && options.timeout != null) params.timeout = Number(options.timeout);
      if (options && options.channel != null) params.channel = String(options.channel);
      return call('bash', params);
    },
    // 插件显式选择共享终端标签：命令在后台运行，页面关闭也不会停止。
    // run 返回 { tabId, state }；用 poll 按偏移读增量输出，stop 发 Ctrl-C，close 关闭标签。
    terminal: {
      run: (command, options) => {
        const params: { command: string; title?: string; channel?: string } = { command: String(command) };
        if (options && options.title != null) params.title = String(options.title);
        if (options && options.channel != null) params.channel = String(options.channel);
        return call('terminal.run', params);
      },
      poll: (tabId, offset) =>
        call('terminal.poll', { tabId: String(tabId), offset: Number(offset) || 0 }),
      stop: (tabId) => call('terminal.stop', { tabId: String(tabId) }),
      close: (tabId) => call('terminal.close', { tabId: String(tabId) }),
      // 向共享终端标签写入输入；appendNewline 默认 true。
      write: (tabId, text, options) => {
        const params: { tabId: string; text: string; appendNewline?: boolean } = {
          tabId: String(tabId),
          text: String(text)
        };
        if (options && options.appendNewline != null) params.appendNewline = !!options.appendNewline;
        return call('terminal.write', params);
      },
      // 列出当前插件创建的标签。
      list: () => call('terminal.list')
    },
    // 会话与消息：读取范围限定当前工作区；send / stop / open 需要聊天页存活。
    chat: {
      listSessions: (options) => {
        const params: { includeSubagents?: boolean; limit?: number } = {};
        if (options && options.includeSubagents != null) params.includeSubagents = !!options.includeSubagents;
        if (options && options.limit != null) params.limit = Number(options.limit);
        return call('chat.listSessions', params);
      },
      createSession: (options) => {
        const params: { title?: string; mode?: string } = {};
        if (options && options.title != null) params.title = String(options.title);
        if (options && options.mode != null) params.mode = String(options.mode);
        return call('chat.createSession', params);
      },
      listMessages: (sessionId, options) => {
        const params: { sessionId: string; limit?: number; before?: number; after?: number } = {
          sessionId: String(sessionId)
        };
        if (options && options.limit != null) params.limit = Number(options.limit);
        if (options && options.before != null) params.before = Number(options.before);
        if (options && options.after != null) params.after = Number(options.after);
        return call('chat.listMessages', params);
      },
      sendMessage: (sessionId, text, options) => {
        const params: { sessionId: string; text: string; interject?: boolean } = {
          sessionId: String(sessionId),
          text: String(text)
        };
        if (options && options.interject != null) params.interject = !!options.interject;
        return call('chat.sendMessage', params);
      },
      listQueuedMessages: (sessionId) =>
        call('chat.listQueuedMessages', { sessionId: String(sessionId) }),
      cancelMessage: (sessionId, options) => {
        const params: { sessionId: string; messageId?: string; all?: boolean } = {
          sessionId: String(sessionId)
        };
        if (options && options.messageId != null) params.messageId = String(options.messageId);
        if (options && options.all != null) params.all = !!options.all;
        return call('chat.cancelMessage', params);
      },
      editMessage: (sessionId, messageId, text) =>
        call('chat.editMessage', {
          sessionId: String(sessionId),
          messageId: String(messageId),
          text: String(text)
        }),
      sendFile: (sessionId, path, options) => {
        const params: {
          sessionId: string;
          path: string;
          name?: string;
          mimeType?: string;
          text?: string;
          channel?: string;
        } = { sessionId: String(sessionId), path: String(path) };
        if (options && options.name != null) params.name = String(options.name);
        if (options && options.mimeType != null) params.mimeType = String(options.mimeType);
        if (options && options.text != null) params.text = String(options.text);
        if (options && options.channel != null) params.channel = String(options.channel);
        return call('chat.sendFile', params);
      },
      setDraft: (text, options) => {
        const params: { text: string; sessionId?: string; append?: boolean } = { text: String(text) };
        if (options && options.sessionId != null) params.sessionId = String(options.sessionId);
        if (options && options.append != null) params.append = !!options.append;
        return call('chat.setDraft', params);
      },
      getDraft: (options) => {
        const params: { sessionId?: string } = {};
        if (options && options.sessionId != null) params.sessionId = String(options.sessionId);
        return call('chat.getDraft', params);
      },
      stop: (sessionId) => call('chat.stop', { sessionId: String(sessionId) }),
      openSession: (sessionId) => call('chat.openSession', { sessionId: String(sessionId) }),
      getSession: (sessionId) => call('chat.getSession', { sessionId: String(sessionId) }),
      renameSession: (sessionId, title) =>
        call('chat.renameSession', { sessionId: String(sessionId), title: String(title) }),
      pinSession: (sessionId, pinned) =>
        call('chat.pinSession', { sessionId: String(sessionId), pinned: !!pinned }),
      deleteSession: (sessionId) => call('chat.deleteSession', { sessionId: String(sessionId) }),
      getRunState: (sessionId) => call('chat.getRunState', { sessionId: String(sessionId) }),
      waitForRun: (sessionId, options) => {
        const params: { sessionId: string; timeoutMs?: number } = { sessionId: String(sessionId) };
        if (options && options.timeoutMs != null) params.timeoutMs = Number(options.timeoutMs);
        return call('chat.waitForRun', params);
      },
      listApprovals: (sessionId) => call('chat.listApprovals', { sessionId: String(sessionId) }),
      resolveToolApproval: (sessionId, requestId, choice) =>
        call('chat.resolveToolApproval', {
          sessionId: String(sessionId),
          requestId: String(requestId),
          choice: String(choice)
        }),
      resolveQuestion: (sessionId, requestId, answers) =>
        call('chat.resolveQuestion', {
          sessionId: String(sessionId),
          requestId: String(requestId),
          answers: answers || []
        }),
      resolvePlanApproval: (sessionId, requestId, choice) =>
        call('chat.resolvePlanApproval', {
          sessionId: String(sessionId),
          requestId: String(requestId),
          choice: String(choice)
        })
    },
    // 模型句柄：直接调用已配置的供应商，不经过聊天页或 Agent 循环。
    model: {
      listProviders: () => call('model.listProviders'),
      listModels: (providerId) => {
        const id = providerId && typeof providerId === 'object' ? providerId.providerId : providerId;
        return call('model.listModels', { providerId: String(id || '') });
      },
      create: (options) => call('model.create', options || {}),
      close: (handleId) => {
        const id = handleId && typeof handleId === 'object' ? handleId.handleId : handleId;
        return call('model.close', { handleId: String(id || '') });
      },
      start: (options) => call('model.start', options || {}),
      read: (options) => call('model.read', options || {}),
      cancel: (streamId) => {
        const id = streamId && typeof streamId === 'object' ? streamId.streamId : streamId;
        return call('model.cancel', { streamId: String(id || '') });
      },
      // start + read 循环；onEvent 逐条收到 text / reasoning / retry / keySwitch，返回最终 read 结果。
      stream: async (options, onEvent) => {
        const source: Record<string, unknown> = options || {};
        const { waitMs: waitMsOption, ...startParams } = source;
        const waitMs = waitMsOption == null ? 15000 : Number(waitMsOption);
        const started: { streamId: string } = await call('model.start', startParams);
        let cursor = 0;
        let result: ModelReadResult;
        do {
          result = await call('model.read', { streamId: started.streamId, cursor: cursor, waitMs: waitMs });
          cursor = result.cursor;
          (result.events || []).forEach((event) => {
            if (typeof onEvent !== 'function') return;
            try {
              onEvent(event);
            } catch (e) {
              console.error('aicode: model event handler failed', e);
            }
          });
        } while (!result.done);
        return result;
      }
    },
    // 仅在插件运行时注册与维护自己的提供商；其它插件或用户自建条目一律不可见。
    providers: {
      register: (providerId, options) => {
        const opts: Partial<Omit<ProviderRegisterOptions, 'providerId'>> = options || {};
        const params: {
          providerId: string;
          name: string;
          format: string;
          baseUrl: string;
          options?: { useResponseApi?: boolean; useResponseWebSocket?: boolean };
        } = {
          providerId: String(providerId || ''),
          name: String(opts.name || ''),
          format: String(opts.format || ''),
          baseUrl: String(opts.baseUrl || '')
        };
        if (opts.useResponseApi != null || opts.useResponseWebSocket != null) {
          params.options = {};
          if (opts.useResponseApi != null) params.options.useResponseApi = !!opts.useResponseApi;
          if (opts.useResponseWebSocket != null) params.options.useResponseWebSocket = !!opts.useResponseWebSocket;
        }
        return call('providers.register', params);
      },
      unregister: (providerId) => call('providers.unregister', { providerId: String(providerId || '') }),
      setBaseUrl: (providerId, baseUrl) =>
        call('providers.setBaseUrl', {
          providerId: String(providerId || ''),
          baseUrl: String(baseUrl || '')
        }),
      listModels: (providerId) => call('providers.listModels', { providerId: String(providerId || '') }),
      addModel: (providerId, model, options) => {
        const params: Record<string, unknown> = {
          providerId: String(providerId || ''),
          model: String(model || '')
        };
        MODEL_METADATA_KEYS.forEach((key) => {
          if (options && options[key] != null) params[key] = options[key];
        });
        return call('providers.addModel', params);
      },
      deleteModel: (providerId, model) =>
        call('providers.deleteModel', {
          providerId: String(providerId || ''),
          model: String(model || '')
        }),
      setModelContext: (providerId, model, contextTokens) =>
        call('providers.setModelContext', {
          providerId: String(providerId || ''),
          model: String(model || ''),
          contextTokens: Number(contextTokens)
        }),
      setApiKey: (providerId, apiKey) =>
        call('providers.setApiKey', {
          providerId: String(providerId || ''),
          apiKey: String(apiKey == null ? '' : apiKey)
        })
    },
    // 文件路径是当前执行环境的真实绝对路径：本地为容器内路径（如 /root/workspace/a.txt），
    // SSH 为远端服务器路径。~ 展开到当前 home，裸相对路径挂到工作区根。
    // 插件自己的数据目录用稳定的 data:// 虚拟根（如 data://config.json），与插件 ID 和执行环境无关。
    fs: {
      read: (path, options) => call('fs.read', fileParams(path, options)),
      write: (path, content, options) =>
        call('fs.write', Object.assign(fileParams(path, options), { content: String(content) })),
      list: (path, options) => call('fs.list', fileParams(path, options)),
      delete: (path, options) => call('fs.delete', fileParams(path, options)),
      stat: (path, options) => call('fs.stat', fileParams(path, options)),
      mkdir: (path, options) => call('fs.mkdir', fileParams(path, options)),
      rename: (from, to, options) => {
        const params: { from: string; to: string; contextKey?: string } = { from: String(from), to: String(to) };
        if (options && options.contextKey != null) params.contextKey = String(options.contextKey);
        return call('fs.rename', params);
      },
      copy: (from, to, options) => {
        const params: { from: string; to: string; overwrite: boolean; contextKey?: string } = {
          from: String(from),
          to: String(to),
          overwrite: !!(options && options.overwrite)
        };
        if (options && options.contextKey != null) params.contextKey = String(options.contextKey);
        return call('fs.copy', params);
      },
      append: (path, content, options) =>
        call('fs.append', Object.assign(fileParams(path, options), { content: String(content) })),
      readBinary: (path, options) => call('fs.readBinary', fileParams(path, options)),
      writeBinary: (path, base64, options) =>
        call('fs.writeBinary', Object.assign(fileParams(path, options), { base64: String(base64) })),
      watch: async (path: string, options: FsWatchOptions | FsChangeHandler, handler?: FsChangeHandler) => {
        if (typeof options === 'function') {
          handler = options;
          options = {};
        }
        if (typeof handler !== 'function') {
          throw new TypeError('watch handler must be a function');
        }

        const params = Object.assign(fileParams(path, options), {
          subscriptionId: 'watch_' + String(nextId++),
          recursive: !!(options && options.recursive)
        });
        let active = true;
        // 先注册接收端，避免宿主首次通知早于订阅确认而丢失。
        const off = window.aicode.events.on<FsChangeEvent>((event) => {
          if (active && event && event.name === 'fs.changed' && event.payload &&
              event.payload.subscriptionId === params.subscriptionId) {
            handler(event.payload);
          }
        });
        try {
          await call('fs.watch', params);
        } catch (error) {
          active = false;
          off();
          throw error;
        }
        return () => {
          if (!active) return Promise.resolve();
          active = false;
          off();
          return call('fs.unwatch', { subscriptionId: params.subscriptionId });
        };
      }
    },
    // 系统剪贴板与分享。
    clipboard: {
      read: () => call('clipboard.read'),
      write: (text) => call('clipboard.write', { text: String(text) })
    },
    share: {
      text: (text, options) => {
        const params: { text: string; title?: string } = { text: String(text) };
        if (options && options.title != null) params.title = String(options.title);
        return call('share.text', params);
      }
    },
    // 插件私有的加密键值存储；list 只返回键名。
    secrets: {
      get: (key) => call('secrets.get', { key: String(key) }),
      set: (key, value) => call('secrets.set', { key: String(key), value: String(value) }),
      delete: (key) => call('secrets.delete', { key: String(key) }),
      list: () => call('secrets.list')
    },
    // 宿主工具目录与执行：只允许内置 / MCP 工具，插件工具（plugin__）不能经此调用。
    // 执行受宿主授权策略约束：需要确认时 execute 会挂起，用 pending / resolve 处理。
    permissions: {
      request: (options) => call('permissions.request', options),
      cancel: (requestId) => call('permissions.cancel', { requestId: String(requestId) })
    },
    tools: {
      list: (options) => {
        const params: { includeSchema?: boolean } = {};
        if (options && options.includeSchema != null) params.includeSchema = !!options.includeSchema;
        return call('tools.list', params);
      },
      // options: { sessionId?, context?: { path?, selection?, language? }, timeoutMs? }
      execute: (name, args, options) => {
        const params: {
          name: string;
          arguments: Record<string, unknown> | Record<string, never>;
          sessionId?: string;
          timeoutMs?: number;
          context?: { path?: string; selection?: string; language?: string };
        } = { name: String(name), arguments: args || {} };
        if (options && options.sessionId != null) params.sessionId = String(options.sessionId);
        if (options && options.timeoutMs != null) params.timeoutMs = Number(options.timeoutMs);
        if (options && options.context) {
          const source = options.context;
          const context: { path?: string; selection?: string; language?: string } = {};
          if (source.path != null) context.path = String(source.path);
          if (source.selection != null) context.selection = String(source.selection);
          if (source.language != null) context.language = String(source.language);
          params.context = context;
        }
        return call('tools.execute', params);
      },
      pending: (sessionId) => {
        const params: { sessionId?: string } = {};
        if (sessionId != null) params.sessionId = String(sessionId);
        return call('tools.pending', params);
      },
      resolve: (requestId, choice) =>
        call('tools.resolve', { requestId: String(requestId), choice: String(choice) })
    },
    mcp: {
      status: () => call('mcp.status')
    },
    // 宿主代理的 HTTP 请求；不注入宿主凭据、不跟随重定向。
    http: {
      request: (options) => call('http.request', options || {})
    },
    // 写宿主日志，便于插件作者在应用日志里排查。
    log: {
      write: (level, message, options) => {
        const params: { level: string; message: string; tag?: string } = {
          level: String(level),
          message: String(message)
        };
        if (options && options.tag != null) params.tag = String(options.tag);
        return call('log.write', params);
      }
    },
    applyTheme: (variables) => {
      Object.keys(variables || {}).forEach((key) => {
        document.documentElement.style.setProperty(key, String(variables[key]));
      });
      try {
        window.dispatchEvent(new CustomEvent('aicode:theme', { detail: variables || {} }));
      } catch (e) {
        // 旧 WebView 不支持 CustomEvent 时忽略。
      }
    }
  };
}
