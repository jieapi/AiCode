/** `contributes.completions` 中的包内补全词表引用；按扩展名 / 文件名匹配编辑器文件。 */
export interface PluginCompletionRef {
  id: string;
  /** 相对于 ZIP 根目录的 `.json` 路径，结构为 `{"words": ["..."]}`，单文件不超过 256 KiB。 */
  file: string;
  /** 不带点的小写扩展名。 */
  extensions?: readonly string[];
  /** 精确匹配的文件名。 */
  filenames?: readonly string[];
}

/**
 * `contributes.languageServers` 中的本地 LSP server。命令从容器 PATH 解析，不接受
 * 包内或绝对/相对路径；声明不会安装、联网或启动进程。
 */
export interface PluginLanguageServerRef {
  id: string;
  name: LocalizedText;
  /** LSP languageId，如 `go`、`typescriptreact`。 */
  languageId: string;
  /** 不带点的小写扩展名。 */
  extensions?: readonly string[];
  /** 精确匹配的文件名。 */
  filenames?: readonly string[];
  /** 非空 argv；首项是容器 PATH 中的简单命令名，后续项不能是路径。 */
  command: readonly [string, ...string[]];
  /** 透传给 LSP initialize，序列化后不超过 32 KiB。 */
  initializationOptions?: Record<string, unknown>;
  /** 透传给 workspace/configuration，序列化后不超过 32 KiB。 */
  settings?: Record<string, unknown>;
  /**
   * 用户点按安装按钮时在本地容器执行的 argv；首项限包管理器，参数逐项加引号，不经过 shell。
   * 声明本身不会安装；缺少启动命令时编辑器会提供安装入口。
   */
  install?: readonly [string, ...string[]];
}

/** `contributes.themes` 中的包内主题文件引用。 */
export interface PluginThemeRef {
  id: string;
  /** 相对于 ZIP 根目录的 `.json` 路径。 */
  file: string;
}

type LocalizedText = string | Record<string, string>;

/** 纯资源主题包的 `plugin.json`，不能声明其他插件能力。 */
export interface ThemePluginManifest {
  $schema?: string;
  manifestVersion: 1;
  id: string;
  name: LocalizedText;
  version: string;
  publisher: string;
  repository: string;
  description: LocalizedText;
  license: string;
  engines: { pluginApi: string };
  icon?: string;
  runtime?: never;
  configPage?: never;
  /** 1 至 8 项，局部 ID 不重复。 */
  contributes: { themes: readonly [PluginThemeRef, ...PluginThemeRef[]] };
}

/** 不透明的 `#RRGGBB` 色值，具体格式由宿主校验。 */
export type ThemePackColor = `#${string}`;

export interface ThemePackSeed {
  primary: ThemePackColor;
  secondary: ThemePackColor;
  tertiary: ThemePackColor;
  background: ThemePackColor;
  surface: ThemePackColor;
  surfaceVariant: ThemePackColor;
  onSurface: ThemePackColor;
  onSurfaceVariant: ThemePackColor;
  outline: ThemePackColor;
  outlineVariant: ThemePackColor;
}

type AtLeastOne<T> = { [K in keyof T]-?: Required<Pick<T, K>> & Partial<Omit<T, K>> }[keyof T];

export type ThemePackIcon = AtLeastOne<{
  file: string;
  lightColor: ThemePackColor;
  darkColor: ThemePackColor;
}>;

export interface ThemePackProviderIcon {
  /** 供应商名称 / ID / 接口地址 / 默认模型或模型名命中的关键词（不区分大小写的子串，1–16 个）。 */
  keywords: readonly string[];
  file: string;
}

export interface ThemePackFileIcon {
  file: string;
  /** 扩展名（不带点，最多 64 个，不区分大小写）。 */
  extensions?: readonly string[];
  /** 精确文件名（最多 64 个，不区分大小写；优先于 extensions）。 */
  names?: readonly string[];
  /** 为 true 时匹配目录，不能同时填写 extensions / names。 */
  directory?: boolean;
}

export interface ThemePackIconRoles {
  normal?: ThemePackColor;
  muted?: ThemePackColor;
  selected?: ThemePackColor;
}

export interface ThemePackEditorColors {
  background: ThemePackColor;
  foreground: ThemePackColor;
  comment: ThemePackColor;
  string: ThemePackColor;
  keyword: ThemePackColor;
  number: ThemePackColor;
  function: ThemePackColor;
  type: ThemePackColor;
  variable: ThemePackColor;
  constant: ThemePackColor;
  operator: ThemePackColor;
  selection?: ThemePackColor;
}

export interface ThemePackEditor {
  light?: ThemePackEditorColors;
  dark?: ThemePackEditorColors;
}

export interface ThemePackTerminal {
  background: ThemePackColor;
  foreground: ThemePackColor;
  cursor: ThemePackColor;
  ansi: readonly [
    ThemePackColor, ThemePackColor, ThemePackColor, ThemePackColor,
    ThemePackColor, ThemePackColor, ThemePackColor, ThemePackColor,
    ThemePackColor, ThemePackColor, ThemePackColor, ThemePackColor,
    ThemePackColor, ThemePackColor, ThemePackColor, ThemePackColor
  ];
}

/** `contributes.themes[].file` 引用的 JSON v1；至少提供一项非空的外观资源。 */
export type ThemePackSpec = { schemaVersion: 1; name: string } & AtLeastOne<{
  app: { light: ThemePackSeed; dark: ThemePackSeed };
  icons: Record<string, ThemePackIcon>;
  /** 键为 Feather 图形名（如 search、trash-2）或 `*` 兜底，全 App 同图形共享。 */
  glyphs: Record<string, ThemePackIcon>;
  /** 按关键词注册供应商 / 模型品牌图标，优先于内置品牌 logo；数组顺序即优先级。 */
  providerIcons: readonly ThemePackProviderIcon[];
  /** 注册文件树图标：目录 / 精确文件名（优先） / 扩展名，命中后优先于内置文件类型图标。 */
  fileIcons: readonly ThemePackFileIcon[];
  iconColors: AtLeastOne<{ light: ThemePackIconRoles; dark: ThemePackIconRoles }>;
  terminal: ThemePackTerminal;
  editor: AtLeastOne<ThemePackEditor>;
  background: { file: string; opacity?: number };
}>;
