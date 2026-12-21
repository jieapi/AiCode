/**
 * AicodeField 与输入控件的联动：Field 在 setup 里 provide 一个响应式状态，
 * 输入控件（AicodeInput / AicodeTextarea / AicodeSelect）通过 useFieldControl 写入
 * 自己的 id / 是否有值 / 禁用 / 多行 / 密码等信息，Field 据此切换描边与浮动标签。
 * 控件不在 Field 内时 useFieldControl 返回 null，控件按独立样式渲染。
 */
import { inject, onBeforeUpdate, provide, reactive, watchEffect } from 'vue';
import type { InjectionKey } from 'vue';

export type FieldControlKind = 'input' | 'textarea' | 'select';

export interface FieldState {
  id: string;
  outlined: boolean;
  filled: boolean;
  disabled: boolean;
  multiline: boolean;
  password: boolean;
}

/** 控件当前值的读取方式：用 getter 而不是 props 对象，兼容 defineModel 的本地值。 */
export interface FieldControlSource {
  value: () => unknown;
  disabled: () => boolean | undefined;
  type: () => string | undefined;
}

const FIELD_CONTEXT = Symbol('AicodeField') as InjectionKey<FieldState>;

let nextFieldId = 0;

export function provideField(): FieldState {
  const field = reactive<FieldState>({
    id: 'aicode-field-' + ++nextFieldId,
    outlined: false,
    filled: false,
    disabled: false,
    multiline: false,
    password: false
  });
  provide(FIELD_CONTEXT, field);
  return field;
}

export function useFieldControl(
  kind: FieldControlKind,
  attrs: Record<string, unknown>,
  source: FieldControlSource
): FieldState | null {
  const injected = inject(FIELD_CONTEXT, null);
  if (!injected) return null;
  const field: FieldState = injected;
  const generatedId = field.id;

  function sync() {
    field.id = (attrs.id as string | undefined) || generatedId;
    field.outlined = true;
    const value = source.value();
    field.filled = kind === 'select' || (value != null && String(value).length > 0);
    field.disabled = !!source.disabled();
    field.multiline = kind === 'textarea';
    field.password = kind === 'input' && source.type() === 'password';
  }

  // attrs 不是响应式对象：props 变化由 watchEffect 跟踪，attrs 变化靠更新前再同步一次。
  watchEffect(sync);
  onBeforeUpdate(sync);
  return field;
}
