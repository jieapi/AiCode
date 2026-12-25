/* 由 plugins/page-sdk/src 构建，勿手改；源码改动请重跑 npm --prefix plugins run build:page-sdk */
"use strict";
(() => {
  // src/aicode-ui/markdown.ts
  var markdownAssetState = {
    ready: false,
    loading: null,
    themeLink: null,
    highlightLink: null
  };
  function escapeHtml(value) {
    const entities = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };
    return String(value == null ? "" : value).replace(/[&<>"']/g, (ch) => entities[ch]);
  }
  function inlineMarkdown(text) {
    let escaped = escapeHtml(text);
    escaped = escaped.replace(/`([^`]+)`/g, "<code>$1</code>");
    escaped = escaped.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
    return escaped;
  }
  function renderMarkdown(text) {
    const lines = String(text || "").replace(/\r\n/g, "\n").split("\n");
    const html = [];
    let inCode = false;
    let codeLines = [];
    let listType = null;
    function closeList() {
      if (listType) {
        html.push("</" + listType + ">");
        listType = null;
      }
    }
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      if (/^```/.test(line)) {
        if (inCode) {
          html.push("<pre><code>" + escapeHtml(codeLines.join("\n")) + "</code></pre>");
          codeLines = [];
          inCode = false;
        } else {
          closeList();
          inCode = true;
        }
        continue;
      }
      if (inCode) {
        codeLines.push(line);
        continue;
      }
      if (!line.trim()) {
        closeList();
        continue;
      }
      const heading = /^(#{1,6})\s+(.*)$/.exec(line);
      if (heading) {
        closeList();
        const level = heading[1].length;
        html.push("<h" + level + ">" + inlineMarkdown(heading[2]) + "</h" + level + ">");
        continue;
      }
      const unordered = /^[-*]\s+(.*)$/.exec(line);
      if (unordered) {
        if (listType !== "ul") {
          closeList();
          html.push("<ul>");
          listType = "ul";
        }
        html.push("<li>" + inlineMarkdown(unordered[1]) + "</li>");
        continue;
      }
      const ordered = /^\d+\.\s+(.*)$/.exec(line);
      if (ordered) {
        if (listType !== "ol") {
          closeList();
          html.push("<ol>");
          listType = "ol";
        }
        html.push("<li>" + inlineMarkdown(ordered[1]) + "</li>");
        continue;
      }
      closeList();
      html.push("<p>" + inlineMarkdown(line) + "</p>");
    }
    closeList();
    if (inCode) {
      html.push("<pre><code>" + escapeHtml(codeLines.join("\n")) + "</code></pre>");
    }
    return html.join("");
  }
  function loadScript(src) {
    return new Promise((resolve, reject) => {
      const script = document.createElement("script");
      script.src = src;
      script.onload = () => {
        resolve();
      };
      script.onerror = () => {
        reject(new Error("failed to load " + src));
      };
      document.head.appendChild(script);
    });
  }
  function ensureMarkdownThemeLinks() {
    if (markdownAssetState.themeLink) return;
    markdownAssetState.themeLink = document.createElement("link");
    markdownAssetState.themeLink.rel = "stylesheet";
    markdownAssetState.themeLink.id = "aicode-markdown-theme";
    document.head.appendChild(markdownAssetState.themeLink);
    markdownAssetState.highlightLink = document.createElement("link");
    markdownAssetState.highlightLink.rel = "stylesheet";
    markdownAssetState.highlightLink.id = "aicode-highlight-theme";
    document.head.appendChild(markdownAssetState.highlightLink);
  }
  function markdownThemeIsDark() {
    const value = getComputedStyle(document.documentElement).getPropertyValue("--aicode-page-bg").trim();
    const match = /^#([0-9a-fA-F]{6})$/.exec(value);
    if (!match) return false;
    const rgb = parseInt(match[1], 16);
    const r = rgb >> 16 & 255;
    const g = rgb >> 8 & 255;
    const b = rgb & 255;
    return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255 < 0.5;
  }
  function applyMarkdownTheme() {
    const { themeLink, highlightLink } = markdownAssetState;
    if (!themeLink || !highlightLink) return;
    const dark = markdownThemeIsDark();
    const markdown = "/__aicode/markdown/" + (dark ? "github-markdown-dark.css" : "github-markdown-light.css");
    const highlight = "/__aicode/markdown/" + (dark ? "highlight-github-dark.min.css" : "highlight-github.min.css");
    if (themeLink.getAttribute("href") !== markdown) {
      themeLink.href = markdown;
    }
    if (highlightLink.getAttribute("href") !== highlight) {
      highlightLink.href = highlight;
    }
  }
  function ensureMarkdownAssets() {
    ensureMarkdownThemeLinks();
    applyMarkdownTheme();
    if (markdownAssetState.ready) return Promise.resolve();
    if (markdownAssetState.loading) return markdownAssetState.loading;
    markdownAssetState.loading = Promise.all([
      loadScript("/__aicode/markdown/marked.min.js"),
      loadScript("/__aicode/markdown/purify.min.js"),
      loadScript("/__aicode/markdown/highlight.min.js")
    ]).then(() => {
      markdownAssetState.ready = true;
    }).catch((error) => {
      markdownAssetState.loading = null;
      throw error;
    });
    return markdownAssetState.loading;
  }
  function renderMarkdownHtml(text) {
    const globals = window;
    if (globals.marked && globals.DOMPurify) {
      try {
        const raw = globals.marked.parse(text, { gfm: true, breaks: false });
        return globals.DOMPurify.sanitize(raw, { ADD_ATTR: ["align", "target"] });
      } catch (e) {
      }
    }
    return renderMarkdown(text);
  }
  function highlightCodeBlocks(root) {
    const globals = window;
    if (!globals.hljs) return;
    Array.prototype.forEach.call(root.querySelectorAll("pre code"), (element) => {
      try {
        globals.hljs.highlightElement(element);
      } catch (e) {
      }
    });
  }
  window.addEventListener("aicode:theme", applyMarkdownTheme);

  // src/aicode-ui/icons.ts
  var ICONS = {
    book: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"></path><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"></path></svg>',
    file: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"></path><polyline points="14 2 14 8 20 8"></polyline><line x1="16" y1="13" x2="8" y2="13"></line><line x1="16" y1="17" x2="8" y2="17"></line></svg>'
  };
  var CHEVRON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="9 18 15 12 9 6"></polyline></svg>';
  var TRASH_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="3 6 5 6 21 6"></polyline><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"></path></svg>';
  var EYE_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"></path><circle cx="12" cy="12" r="3"></circle></svg>';
  var EYE_OFF_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-4.23 5.67M14.12 14.12a3 3 0 0 1-4.24-4.24"></path><line x1="1" y1="1" x2="23" y2="23"></line></svg>';

  // vue-global:aicode:vue-global
  var Vue = window.Vue;
  if (!Vue) throw new Error("Aicode page requires /__aicode/vue.global.prod.js");
  var Fragment = Vue.Fragment;
  var Teleport = Vue.Teleport;
  var computed = Vue.computed;
  var createBlock = Vue.createBlock;
  var createCommentVNode = Vue.createCommentVNode;
  var createElementBlock = Vue.createElementBlock;
  var createElementVNode = Vue.createElementVNode;
  var defineComponent = Vue.defineComponent;
  var inject = Vue.inject;
  var mergeModels = Vue.mergeModels;
  var mergeProps = Vue.mergeProps;
  var nextTick = Vue.nextTick;
  var normalizeClass = Vue.normalizeClass;
  var normalizeStyle = Vue.normalizeStyle;
  var onBeforeUnmount = Vue.onBeforeUnmount;
  var onBeforeUpdate = Vue.onBeforeUpdate;
  var onMounted = Vue.onMounted;
  var onUnmounted = Vue.onUnmounted;
  var onUpdated = Vue.onUpdated;
  var openBlock = Vue.openBlock;
  var provide = Vue.provide;
  var reactive = Vue.reactive;
  var ref = Vue.ref;
  var renderList = Vue.renderList;
  var renderSlot = Vue.renderSlot;
  var toDisplayString = Vue.toDisplayString;
  var unref = Vue.unref;
  var useAttrs = Vue.useAttrs;
  var useModel = Vue.useModel;
  var useSlots = Vue.useSlots;
  var watch = Vue.watch;
  var watchEffect = Vue.watchEffect;
  var withModifiers = Vue.withModifiers;

  // src/aicode-ui/components/AicodeBadge.vue
  var AicodeBadge_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeBadge" },
    __name: "AicodeBadge",
    props: {
      text: { type: String, required: false, default: "" },
      kind: { type: String, required: false, default: "" }
    },
    setup(__props) {
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock(
          "span",
          {
            class: normalizeClass("aicode-badge" + (__props.kind ? " aicode-badge-" + __props.kind : ""))
          },
          toDisplayString(__props.text),
          3
          /* TEXT, CLASS */
        );
      };
    }
  });

  // src/aicode-ui/components/AicodeCard.vue
  var _hoisted_1 = { class: "aicode-card" };
  var AicodeCard_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeCard" },
    __name: "AicodeCard",
    setup(__props) {
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("div", _hoisted_1, [
          renderSlot(_ctx.$slots, "default")
        ]);
      };
    }
  });

  // src/aicode-ui/components/AicodeGroup.vue
  var _hoisted_12 = { class: "aicode-group" };
  var _hoisted_2 = ["data-collapsible", "data-expanded", "aria-expanded"];
  var _hoisted_3 = ["innerHTML"];
  var _hoisted_4 = ["hidden"];
  var AicodeGroup_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeGroup" },
    __name: "AicodeGroup",
    props: /* @__PURE__ */ mergeModels({
      title: { type: String, required: false, default: "" },
      collapsible: { type: Boolean, required: false, default: false }
    }, {
      "expanded": { type: Boolean, ...{ default: true } },
      "expandedModifiers": {}
    }),
    emits: ["update:expanded"],
    setup(__props) {
      const props = __props;
      const expanded = useModel(__props, "expanded");
      function toggleExpanded() {
        if (props.collapsible) expanded.value = !expanded.value;
      }
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("div", _hoisted_12, [
          __props.title ? (openBlock(), createElementBlock("button", {
            key: 0,
            class: "aicode-group-header",
            type: "button",
            "data-collapsible": String(__props.collapsible),
            "data-expanded": __props.collapsible ? String(expanded.value) : "true",
            "aria-expanded": __props.collapsible ? String(expanded.value) : "true",
            onClick: toggleExpanded
          }, [
            createElementVNode(
              "span",
              null,
              toDisplayString(__props.title),
              1
              /* TEXT */
            ),
            __props.collapsible ? (openBlock(), createElementBlock("span", {
              key: 0,
              class: "aicode-chevron",
              innerHTML: unref(CHEVRON)
            }, null, 8, _hoisted_3)) : createCommentVNode("v-if", true)
          ], 8, _hoisted_2)) : createCommentVNode("v-if", true),
          createElementVNode("div", {
            class: "aicode-card",
            hidden: __props.collapsible && !expanded.value
          }, [
            renderSlot(_ctx.$slots, "default")
          ], 8, _hoisted_4)
        ]);
      };
    }
  });

  // src/aicode-ui/components/AicodeRow.vue
  var _hoisted_13 = ["data-checked"];
  var _hoisted_22 = ["innerHTML"];
  var _hoisted_32 = { class: "aicode-row-main" };
  var _hoisted_42 = { class: "aicode-row-title" };
  var _hoisted_5 = { class: "aicode-row-title-text" };
  var _hoisted_6 = { class: "aicode-row-subtitle" };
  var _hoisted_7 = ["innerHTML"];
  var AicodeRow_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeRow" },
    __name: "AicodeRow",
    props: {
      title: { type: String, required: false, default: "" },
      subtitle: { type: String, required: false, default: "" },
      badge: { type: String, required: false, default: "" },
      badgeKind: { type: String, required: false, default: "" },
      icon: { type: String, required: false, default: "" },
      chevron: { type: Boolean, required: false, default: true },
      selectable: { type: Boolean, required: false, default: false },
      selected: { type: Boolean, required: false, default: false }
    },
    emits: ["click"],
    setup(__props, { emit: __emit }) {
      const emit = __emit;
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("button", {
          class: "aicode-row",
          type: "button",
          onClick: _cache[0] || (_cache[0] = ($event) => emit("click", $event))
        }, [
          __props.selectable ? (openBlock(), createElementBlock("span", {
            key: 0,
            class: "aicode-checkbox",
            "data-checked": String(!!__props.selected)
          }, null, 8, _hoisted_13)) : createCommentVNode("v-if", true),
          __props.icon ? (openBlock(), createElementBlock("span", {
            key: 1,
            class: "aicode-row-icon",
            innerHTML: unref(ICONS)[__props.icon] || unref(ICONS).book
          }, null, 8, _hoisted_22)) : createCommentVNode("v-if", true),
          createElementVNode("span", _hoisted_32, [
            createElementVNode("span", _hoisted_42, [
              createElementVNode(
                "span",
                _hoisted_5,
                toDisplayString(__props.title),
                1
                /* TEXT */
              ),
              __props.badge ? (openBlock(), createElementBlock(
                "span",
                {
                  key: 0,
                  class: normalizeClass("aicode-badge" + (__props.badgeKind ? " aicode-badge-" + __props.badgeKind : ""))
                },
                toDisplayString(__props.badge),
                3
                /* TEXT, CLASS */
              )) : createCommentVNode("v-if", true)
            ]),
            createElementVNode(
              "span",
              _hoisted_6,
              toDisplayString(__props.subtitle),
              1
              /* TEXT */
            )
          ]),
          __props.chevron ? (openBlock(), createElementBlock("span", {
            key: 2,
            class: "aicode-row-chevron",
            innerHTML: unref(CHEVRON)
          }, null, 8, _hoisted_7)) : createCommentVNode("v-if", true)
        ]);
      };
    }
  });

  // src/aicode-ui/field.ts
  var FIELD_CONTEXT = /* @__PURE__ */ Symbol("AicodeField");
  var nextFieldId = 0;
  function provideField() {
    const field = reactive({
      id: "aicode-field-" + ++nextFieldId,
      outlined: false,
      filled: false,
      disabled: false,
      multiline: false,
      password: false
    });
    provide(FIELD_CONTEXT, field);
    return field;
  }
  function useFieldControl(kind, attrs, source) {
    const injected = inject(FIELD_CONTEXT, null);
    if (!injected) return null;
    const field = injected;
    const generatedId = field.id;
    function sync() {
      field.id = attrs.id || generatedId;
      field.outlined = true;
      const value = source.value();
      field.filled = kind === "select" || value != null && String(value).length > 0;
      field.disabled = !!source.disabled();
      field.multiline = kind === "textarea";
      field.password = kind === "input" && source.type() === "password";
    }
    watchEffect(sync);
    onBeforeUpdate(sync);
    return field;
  }

  // src/aicode-ui/components/AicodeField.vue
  var _hoisted_14 = ["data-label", "data-filled", "data-disabled", "data-multiline", "data-password"];
  var _hoisted_23 = ["for"];
  var _hoisted_33 = {
    key: 1,
    class: "aicode-field-outline",
    "aria-hidden": "true"
  };
  var _hoisted_43 = { key: 0 };
  var AicodeField_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeField" },
    __name: "AicodeField",
    props: {
      label: { type: String, required: false, default: "" }
    },
    setup(__props) {
      const field = provideField();
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("div", {
          class: normalizeClass(unref(field).outlined ? "aicode-outlined-field aicode-text-field" : "aicode-field"),
          "data-label": String(!!__props.label),
          "data-filled": String(unref(field).filled),
          "data-disabled": String(unref(field).disabled),
          "data-multiline": String(unref(field).multiline),
          "data-password": String(unref(field).password)
        }, [
          __props.label ? (openBlock(), createElementBlock("label", {
            key: 0,
            class: normalizeClass(unref(field).outlined ? "aicode-field-label" : void 0),
            for: unref(field).outlined ? unref(field).id : void 0
          }, toDisplayString(__props.label), 11, _hoisted_23)) : createCommentVNode("v-if", true),
          renderSlot(_ctx.$slots, "default"),
          unref(field).outlined ? (openBlock(), createElementBlock("fieldset", _hoisted_33, [
            __props.label ? (openBlock(), createElementBlock("legend", _hoisted_43, [
              createElementVNode(
                "span",
                null,
                toDisplayString(__props.label),
                1
                /* TEXT */
              )
            ])) : createCommentVNode("v-if", true)
          ])) : createCommentVNode("v-if", true)
        ], 10, _hoisted_14);
      };
    }
  });

  // src/aicode-ui/components/AicodeSegmented.vue
  var _hoisted_15 = ["aria-selected", "aria-pressed", "disabled", "onClick"];
  var AicodeSegmented_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeSegmented" },
    __name: "AicodeSegmented",
    props: /* @__PURE__ */ mergeModels({
      options: { type: Array, required: false, default: () => [] },
      disabled: { type: Boolean, required: false, default: false }
    }, {
      "modelValue": { type: String, ...{ default: "" } },
      "modelModifiers": {}
    }),
    emits: ["update:modelValue"],
    setup(__props) {
      const props = __props;
      const model = useModel(__props, "modelValue");
      const selectedIndex = computed(() => {
        let index = 0;
        props.options.forEach((option, i) => {
          if (option.value === model.value) index = i;
        });
        return index;
      });
      function select(value) {
        if (!props.disabled) model.value = value;
      }
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock(
          "div",
          {
            class: normalizeClass("aicode-segmented" + (__props.disabled ? " aicode-segmented-disabled" : ""))
          },
          [
            __props.options.length ? (openBlock(), createElementBlock(
              "span",
              {
                key: 0,
                class: "aicode-segmented-thumb",
                style: normalizeStyle({
                  width: "calc((100% - 6px) / " + __props.options.length + ")",
                  transform: "translateX(" + selectedIndex.value * 100 + "%)"
                })
              },
              null,
              4
              /* STYLE */
            )) : createCommentVNode("v-if", true),
            (openBlock(true), createElementBlock(
              Fragment,
              null,
              renderList(__props.options, (option, index) => {
                return openBlock(), createElementBlock("button", {
                  key: index,
                  class: "aicode-segment",
                  type: "button",
                  role: "tab",
                  "aria-selected": String(model.value === option.value),
                  "aria-pressed": String(model.value === option.value),
                  disabled: __props.disabled,
                  onClick: ($event) => select(option.value)
                }, toDisplayString(option.label), 9, _hoisted_15);
              }),
              128
              /* KEYED_FRAGMENT */
            ))
          ],
          2
          /* CLASS */
        );
      };
    }
  });

  // src/aicode-ui/components/AicodeButton.vue
  var _hoisted_16 = ["disabled"];
  var AicodeButton_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeButton" },
    __name: "AicodeButton",
    props: {
      variant: { type: String, required: false, default: "" },
      compact: { type: Boolean, required: false, default: false },
      disabled: { type: Boolean, required: false, default: false }
    },
    emits: ["click"],
    setup(__props, { emit: __emit }) {
      const props = __props;
      const emit = __emit;
      function onClick(event) {
        if (!props.disabled) emit("click", event);
      }
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("button", {
          class: normalizeClass("aicode-button" + (__props.variant ? " aicode-button-" + __props.variant : "") + (__props.compact ? " aicode-button-compact" : "")),
          type: "button",
          disabled: __props.disabled,
          onClick
        }, [
          renderSlot(_ctx.$slots, "default")
        ], 10, _hoisted_16);
      };
    }
  });

  // src/aicode-ui/components/AicodeEmpty.vue
  var _hoisted_17 = { class: "aicode-empty" };
  var AicodeEmpty_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeEmpty" },
    __name: "AicodeEmpty",
    props: {
      text: { type: String, required: false, default: "" }
    },
    setup(__props) {
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock(
          "div",
          _hoisted_17,
          toDisplayString(__props.text),
          1
          /* TEXT */
        );
      };
    }
  });

  // src/aicode-ui/components/AicodeMarkdown.vue
  var _hoisted_18 = ["innerHTML"];
  var AicodeMarkdown_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeMarkdown" },
    __name: "AicodeMarkdown",
    props: {
      text: { type: String, required: false, default: "" }
    },
    setup(__props) {
      const props = __props;
      const root = ref(null);
      const enhanced = ref(false);
      function highlight() {
        const element = root.value;
        if (!enhanced.value || !element) return;
        highlightCodeBlocks(element);
      }
      function html() {
        const text = String(props.text || "");
        return enhanced.value ? renderMarkdownHtml(text) : renderMarkdown(text);
      }
      onMounted(() => {
        ensureMarkdownAssets().then(() => {
          enhanced.value = true;
          nextTick(highlight);
        }).catch(() => {
        });
      });
      onUpdated(highlight);
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("div", {
          ref_key: "root",
          ref: root,
          class: "aicode-markdown markdown-body",
          innerHTML: html()
        }, null, 8, _hoisted_18);
      };
    }
  });

  // src/aicode-ui/components/AicodeIconButton.vue
  var _hoisted_19 = ["aria-label"];
  var AicodeIconButton_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeIconButton" },
    __name: "AicodeIconButton",
    props: {
      label: { type: String, required: false, default: "" }
    },
    emits: ["click"],
    setup(__props, { emit: __emit }) {
      const emit = __emit;
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("button", {
          class: "aicode-icon-button",
          type: "button",
          "aria-label": __props.label,
          onClick: _cache[0] || (_cache[0] = ($event) => emit("click", $event))
        }, [
          renderSlot(_ctx.$slots, "default")
        ], 8, _hoisted_19);
      };
    }
  });

  // src/aicode-ui/components/AicodeSwipeRow.vue
  var _hoisted_110 = { class: "aicode-swipe-row" };
  var _hoisted_24 = ["aria-label"];
  var _hoisted_34 = ["innerHTML"];
  var SWIPE_REVEAL = 112;
  var AicodeSwipeRow_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeSwipeRow" },
    __name: "AicodeSwipeRow",
    props: {
      disabled: { type: Boolean, required: false, default: false },
      actionText: { type: String, required: false, default: "删除" }
    },
    emits: ["delete"],
    setup(__props, { emit: __emit }) {
      const props = __props;
      const emit = __emit;
      const offset = ref(0);
      const transition = ref("none");
      let startX = 0;
      let startY = 0;
      let startOffset = 0;
      let horizontal = false;
      let settleTimer = null;
      let deleteTimer = null;
      const progress = computed(() => Math.min(1, Math.max(0, -offset.value / SWIPE_REVEAL)));
      function clamp(value) {
        return Math.max(-SWIPE_REVEAL * 1.15, Math.min(0, value));
      }
      function animateTo(target, spec) {
        transition.value = spec;
        offset.value = target;
        if (settleTimer) clearTimeout(settleTimer);
        settleTimer = setTimeout(() => {
          transition.value = "none";
          settleTimer = null;
        }, 320);
      }
      function close() {
        animateTo(0, "transform 0.2s cubic-bezier(0.2, 0, 0, 1)");
      }
      function onTouchStart(event) {
        if (props.disabled || !event.touches.length) return;
        startX = event.touches[0].clientX;
        startY = event.touches[0].clientY;
        startOffset = offset.value;
        horizontal = false;
        transition.value = "none";
      }
      function onTouchMove(event) {
        if (props.disabled || !event.touches.length) return;
        const touch = event.touches[0];
        const dx = touch.clientX - startX;
        const dy = touch.clientY - startY;
        if (!horizontal) {
          if (Math.abs(dx) < 6 || Math.abs(dx) <= Math.abs(dy)) return;
          horizontal = dx < 0 || startOffset < 0;
          if (!horizontal) return;
        }
        event.preventDefault();
        offset.value = clamp(startOffset + dx);
      }
      function onTouchEnd() {
        if (!horizontal) return;
        horizontal = false;
        if (offset.value < -SWIPE_REVEAL / 2) {
          animateTo(-SWIPE_REVEAL, "transform 0.28s cubic-bezier(0.34, 1.4, 0.64, 1)");
        } else {
          animateTo(0, "transform 0.2s cubic-bezier(0.2, 0, 0, 1)");
        }
      }
      function onClickCapture(event) {
        if (offset.value < -10) {
          event.stopPropagation();
          event.preventDefault();
          close();
        }
      }
      function onDeleteClick() {
        if (props.disabled) return;
        transition.value = "transform 0.18s ease-out";
        offset.value = 0;
        if (deleteTimer) clearTimeout(deleteTimer);
        deleteTimer = setTimeout(() => {
          deleteTimer = null;
          emit("delete");
        }, 180);
      }
      watch(() => props.disabled, (disabled) => {
        if (disabled && offset.value !== 0) {
          transition.value = "none";
          offset.value = 0;
        }
      });
      onUnmounted(() => {
        if (settleTimer) clearTimeout(settleTimer);
        if (deleteTimer) clearTimeout(deleteTimer);
      });
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("div", _hoisted_110, [
          !__props.disabled ? (openBlock(), createElementBlock("button", {
            key: 0,
            class: "aicode-swipe-action",
            type: "button",
            "aria-label": __props.actionText,
            style: normalizeStyle({
              opacity: String(Math.min(1, progress.value * 1.2)),
              transform: "scale(" + (0.4 + 0.6 * progress.value) + ", " + (0.7 + 0.3 * progress.value) + ")"
            }),
            onClick: onDeleteClick
          }, [
            createElementVNode("span", {
              class: "aicode-swipe-icon",
              innerHTML: unref(TRASH_ICON)
            }, null, 8, _hoisted_34),
            createElementVNode(
              "span",
              null,
              toDisplayString(__props.actionText),
              1
              /* TEXT */
            )
          ], 12, _hoisted_24)) : createCommentVNode("v-if", true),
          createElementVNode(
            "div",
            {
              class: "aicode-swipe-content",
              style: normalizeStyle({
                transform: offset.value ? "translateX(" + offset.value + "px)" : "",
                transition: transition.value
              }),
              "on:clickCapture": onClickCapture,
              onTouchstart: onTouchStart,
              onTouchmove: onTouchMove,
              onTouchend: onTouchEnd,
              onTouchcancel: onTouchEnd
            },
            [
              renderSlot(_ctx.$slots, "default")
            ],
            36
            /* STYLE, NEED_HYDRATION */
          )
        ]);
      };
    }
  });

  // src/aicode-ui/components/AicodeSwitch.vue
  var _hoisted_111 = ["aria-checked", "disabled"];
  var AicodeSwitch_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeSwitch" },
    __name: "AicodeSwitch",
    props: /* @__PURE__ */ mergeModels({
      disabled: { type: Boolean, required: false, default: false }
    }, {
      "modelValue": { type: Boolean, ...{ default: false } },
      "modelModifiers": {}
    }),
    emits: ["update:modelValue"],
    setup(__props) {
      const props = __props;
      const model = useModel(__props, "modelValue");
      function toggle() {
        if (!props.disabled) model.value = !model.value;
      }
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("button", {
          class: "aicode-switch",
          type: "button",
          role: "switch",
          "aria-checked": String(!!model.value),
          disabled: __props.disabled,
          onClick: toggle
        }, [..._cache[0] || (_cache[0] = [
          createElementVNode(
            "span",
            { class: "aicode-switch-thumb" },
            null,
            -1
            /* CACHED */
          )
        ])], 8, _hoisted_111);
      };
    }
  });

  // src/aicode-ui/components/AicodeInput.vue
  var _hoisted_112 = ["id", "type", "value", "placeholder", "disabled"];
  var _hoisted_25 = {
    key: 1,
    class: "aicode-password-field"
  };
  var _hoisted_35 = ["id", "type", "value", "placeholder", "disabled"];
  var _hoisted_44 = ["disabled", "aria-label", "aria-pressed", "innerHTML"];
  var AicodeInput_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeInput", inheritAttrs: false },
    __name: "AicodeInput",
    props: /* @__PURE__ */ mergeModels({
      placeholder: { type: String, required: false, default: "" },
      disabled: { type: Boolean, required: false, default: false },
      type: { type: String, required: false, default: "text" }
    }, {
      "modelValue": { type: String, ...{ default: "" } },
      "modelModifiers": {}
    }),
    emits: ["update:modelValue"],
    setup(__props) {
      const props = __props;
      const model = useModel(__props, "modelValue");
      const attrs = useAttrs();
      const field = useFieldControl("input", attrs, {
        value: () => model.value,
        disabled: () => props.disabled,
        type: () => props.type
      });
      const inputRef = ref(null);
      const passwordVisible = ref(false);
      const password = computed(() => props.type === "password");
      watch(() => props.type, () => {
        passwordVisible.value = false;
      });
      function onInput(event) {
        model.value = event.target.value;
      }
      function togglePassword() {
        if (props.disabled) return;
        const input = inputRef.value;
        if (!input) return;
        const focused = document.activeElement === input;
        const start = input.selectionStart;
        const end = input.selectionEnd;
        const direction = input.selectionDirection;
        passwordVisible.value = !passwordVisible.value;
        if (focused) {
          nextTick(() => {
            input.setSelectionRange(start, end, direction != null ? direction : void 0);
          });
        }
      }
      return (_ctx, _cache) => {
        var _a, _b;
        return !password.value ? (openBlock(), createElementBlock("input", mergeProps({
          key: 0,
          ref_key: "inputRef",
          ref: inputRef,
          class: "aicode-input",
          id: (_a = unref(field)) == null ? void 0 : _a.id,
          type: __props.type,
          value: model.value,
          placeholder: __props.placeholder,
          disabled: __props.disabled,
          onInput
        }, unref(attrs)), null, 16, _hoisted_112)) : (openBlock(), createElementBlock("div", _hoisted_25, [
          createElementVNode("input", mergeProps({
            ref_key: "inputRef",
            ref: inputRef,
            class: "aicode-input",
            id: (_b = unref(field)) == null ? void 0 : _b.id,
            type: passwordVisible.value ? "text" : __props.type,
            value: model.value,
            placeholder: __props.placeholder,
            disabled: __props.disabled,
            onInput
          }, unref(attrs)), null, 16, _hoisted_35),
          createElementVNode("button", {
            class: "aicode-password-toggle",
            type: "button",
            disabled: __props.disabled,
            "aria-label": passwordVisible.value ? "Hide password" : "Show password",
            "aria-pressed": String(passwordVisible.value),
            onPointerdown: _cache[0] || (_cache[0] = withModifiers(() => {
            }, ["prevent"])),
            onClick: togglePassword,
            innerHTML: passwordVisible.value ? unref(EYE_OFF_ICON) : unref(EYE_ICON)
          }, null, 40, _hoisted_44)
        ]));
      };
    }
  });

  // src/aicode-ui/components/AicodeTextarea.vue
  var _hoisted_113 = ["id", "value", "placeholder", "disabled"];
  var AicodeTextarea_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeTextarea" },
    __name: "AicodeTextarea",
    props: /* @__PURE__ */ mergeModels({
      placeholder: { type: String, required: false, default: "" },
      disabled: { type: Boolean, required: false, default: false }
    }, {
      "modelValue": { type: String, ...{ default: "" } },
      "modelModifiers": {}
    }),
    emits: ["update:modelValue"],
    setup(__props) {
      const props = __props;
      const model = useModel(__props, "modelValue");
      const attrs = useAttrs();
      const field = useFieldControl("textarea", attrs, {
        value: () => model.value,
        disabled: () => props.disabled,
        type: () => void 0
      });
      function onInput(event) {
        model.value = event.target.value;
      }
      return (_ctx, _cache) => {
        var _a;
        return openBlock(), createElementBlock("textarea", {
          class: "aicode-textarea",
          id: (_a = unref(field)) == null ? void 0 : _a.id,
          value: model.value,
          placeholder: __props.placeholder,
          disabled: __props.disabled,
          onInput
        }, null, 40, _hoisted_113);
      };
    }
  });

  // src/aicode-ui/components/AicodeSelect.vue
  var _hoisted_114 = ["id", "value", "disabled"];
  var _hoisted_26 = ["value"];
  var AicodeSelect_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeSelect" },
    __name: "AicodeSelect",
    props: /* @__PURE__ */ mergeModels({
      options: { type: Array, required: false, default: () => [] },
      disabled: { type: Boolean, required: false, default: false }
    }, {
      "modelValue": { type: String, ...{ default: "" } },
      "modelModifiers": {}
    }),
    emits: ["update:modelValue"],
    setup(__props) {
      const props = __props;
      const model = useModel(__props, "modelValue");
      const attrs = useAttrs();
      const field = useFieldControl("select", attrs, {
        value: () => model.value,
        disabled: () => props.disabled,
        type: () => void 0
      });
      function onChange(event) {
        model.value = event.target.value;
      }
      return (_ctx, _cache) => {
        var _a;
        return openBlock(), createElementBlock("select", {
          class: "aicode-select",
          id: (_a = unref(field)) == null ? void 0 : _a.id,
          value: model.value,
          disabled: __props.disabled,
          onChange
        }, [
          (openBlock(true), createElementBlock(
            Fragment,
            null,
            renderList(__props.options, (option, index) => {
              return openBlock(), createElementBlock("option", {
                key: index,
                value: option.value
              }, toDisplayString(option.label), 9, _hoisted_26);
            }),
            128
            /* KEYED_FRAGMENT */
          ))
        ], 40, _hoisted_114);
      };
    }
  });

  // src/aicode-ui/components/AicodeDivider.vue
  var AicodeDivider_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeDivider" },
    __name: "AicodeDivider",
    props: {
      flat: { type: Boolean, required: false, default: false }
    },
    setup(__props) {
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock(
          "div",
          {
            class: normalizeClass("aicode-divider" + (__props.flat ? " aicode-divider-flat" : ""))
          },
          null,
          2
          /* CLASS */
        );
      };
    }
  });

  // src/aicode-ui/components/AicodeInfoRow.vue
  var _hoisted_115 = { class: "aicode-info-row" };
  var AicodeInfoRow_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeInfoRow" },
    __name: "AicodeInfoRow",
    props: {
      label: { type: String, required: false, default: "" },
      value: { type: String, required: false, default: "" }
    },
    setup(__props) {
      return (_ctx, _cache) => {
        return openBlock(), createElementBlock("div", _hoisted_115, [
          createElementVNode(
            "span",
            null,
            toDisplayString(__props.label),
            1
            /* TEXT */
          ),
          createElementVNode(
            "span",
            null,
            toDisplayString(__props.value),
            1
            /* TEXT */
          )
        ]);
      };
    }
  });

  // src/aicode-ui/overlay.ts
  var overlayStack = [];
  var overlayBackWired = false;
  var overlayRequest = Promise.resolve();
  var lastOverlaySignature = "";
  var overlaySyncScheduled = false;
  var overlayScrollLocks = 0;
  var overlayBodyOverflow = "";
  function overlayBridge() {
    const aicode = window.aicode;
    if (!aicode || !aicode.ui) return void 0;
    return aicode.ui;
  }
  function lockOverlayScroll() {
    if (overlayScrollLocks === 0) {
      overlayBodyOverflow = document.body.style.overflow;
      document.body.style.overflow = "hidden";
    }
    overlayScrollLocks++;
  }
  function unlockOverlayScroll() {
    overlayScrollLocks--;
    if (overlayScrollLocks === 0) document.body.style.overflow = overlayBodyOverflow;
  }
  function topOverlayRect() {
    for (let i = overlayStack.length - 1; i >= 0; i--) {
      const provider = overlayStack[i].rect;
      if (!provider) continue;
      const rect = provider();
      if (rect && rect.width > 0 && rect.height > 0) return rect;
    }
    return null;
  }
  function syncOverlayBackground() {
    const active = overlayStack.length > 0;
    const rect = active ? topOverlayRect() : null;
    const signature = active ? rect ? [
      Math.round(rect.left),
      Math.round(rect.top),
      Math.round(rect.width),
      Math.round(rect.height),
      Math.round(rect.topRadius),
      Math.round(rect.bottomRadius)
    ].join(",") : "no-rect" : "off";
    if (signature === lastOverlaySignature) return;
    const bridge = overlayBridge();
    if (!bridge || typeof bridge.setOverlay !== "function") return;
    lastOverlaySignature = signature;
    overlayRequest = overlayRequest.then(() => bridge.setOverlay(active, rect != null ? rect : void 0)).catch(() => {
      lastOverlaySignature = "";
    });
  }
  function scheduleOverlaySync() {
    if (overlaySyncScheduled) return;
    overlaySyncScheduled = true;
    requestAnimationFrame(() => {
      overlaySyncScheduled = false;
      syncOverlayBackground();
    });
  }
  function trackOverlayMotion(duration) {
    const until = Date.now() + duration;
    setTimeout(function tick() {
      syncOverlayBackground();
      if (overlayStack.length && Date.now() < until) setTimeout(tick, 30);
    }, 16);
  }
  window.addEventListener("resize", () => {
    if (overlayStack.length) scheduleOverlaySync();
  });
  function ensureOverlayBack() {
    const bridge = overlayBridge();
    if (overlayBackWired || !bridge || typeof bridge.onBack !== "function") return;
    overlayBackWired = true;
    bridge.onBack(() => {
      const top = overlayStack[overlayStack.length - 1];
      if (!top) return false;
      top.close();
      return true;
    });
  }
  function pushOverlay(close, rectProvider) {
    ensureOverlayBack();
    for (let i = 0; i < overlayStack.length; i++) {
      if (overlayStack[i].close === close) return;
    }
    overlayStack.push({ close, rect: rectProvider || null });
    scheduleOverlaySync();
  }
  function removeOverlay(close) {
    for (let i = overlayStack.length - 1; i >= 0; i--) {
      if (overlayStack[i].close === close) {
        overlayStack.splice(i, 1);
        break;
      }
    }
    scheduleOverlaySync();
  }
  function isWideViewport() {
    return window.innerWidth >= 600;
  }

  // src/aicode-ui/components/AicodeBottomSheet.vue
  var _hoisted_116 = { class: "aicode-sheet-title" };
  var _hoisted_27 = { class: "aicode-sheet-body" };
  var AicodeBottomSheet_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeBottomSheet" },
    __name: "AicodeBottomSheet",
    props: /* @__PURE__ */ mergeModels({
      title: { type: String, required: false, default: "" }
    }, {
      "modelValue": { type: Boolean, ...{ default: false } },
      "modelModifiers": {}
    }),
    emits: ["update:modelValue"],
    setup(__props) {
      const open = useModel(__props, "modelValue");
      const shown = ref(false);
      const closing = ref(false);
      const dragging = ref(false);
      const offset = ref(0);
      const maskOpacity = ref(1);
      const sheetRef = ref(null);
      let closeTimer = null;
      let drag = null;
      let bodyLocked = false;
      function lockBody() {
        if (bodyLocked) return;
        lockOverlayScroll();
        bodyLocked = true;
      }
      function unlockBody() {
        if (!bodyLocked) return;
        unlockOverlayScroll();
        bodyLocked = false;
      }
      function sheetRect() {
        const el = sheetRef.value;
        if (!el) return null;
        const rect = el.getBoundingClientRect();
        const wide = isWideViewport();
        return {
          left: rect.left,
          top: rect.top,
          width: rect.width,
          height: rect.height,
          topRadius: wide ? 16 : 28,
          bottomRadius: wide ? 16 : 0,
          coversBottom: true
        };
      }
      function requestClose() {
        if (!shown.value || closing.value) return;
        closing.value = true;
        dragging.value = false;
        drag = null;
        const height = sheetRef.value ? sheetRef.value.offsetHeight : window.innerHeight * 0.5;
        offset.value = isWideViewport() ? 0 : height;
        maskOpacity.value = 0;
        scheduleOverlaySync();
        trackOverlayMotion(260);
        closeTimer = setTimeout(() => {
          closeTimer = null;
          shown.value = false;
          closing.value = false;
          offset.value = 0;
          maskOpacity.value = 1;
          unlockBody();
          removeOverlay(requestClose);
          open.value = false;
        }, 220);
      }
      watch(open, (visible) => {
        if (visible) {
          if (closeTimer) {
            clearTimeout(closeTimer);
            closeTimer = null;
          }
          closing.value = false;
          offset.value = 0;
          maskOpacity.value = 1;
          shown.value = true;
          lockBody();
          pushOverlay(requestClose, sheetRect);
          trackOverlayMotion(300);
        } else if (shown.value && !closing.value) {
          requestClose();
        }
      }, { immediate: true });
      function startDrag(event) {
        if (isWideViewport() || !shown.value || closing.value) return;
        if (event.button != null && event.button !== 0) return;
        const target = event.target;
        if (target && typeof target.closest === "function" && target.closest("button")) return;
        drag = {
          startY: event.clientY,
          lastY: event.clientY,
          lastTime: Date.now(),
          velocity: 0,
          moved: false
        };
        dragging.value = true;
        offset.value = 0;
        const currentTarget = event.currentTarget;
        if (currentTarget && currentTarget.setPointerCapture && event.pointerId != null) {
          try {
            currentTarget.setPointerCapture(event.pointerId);
          } catch (e) {
          }
        }
        event.preventDefault();
      }
      function moveDrag(event) {
        if (!drag) return;
        const now = Date.now();
        let delta = event.clientY - drag.startY;
        if (Math.abs(delta) > 4) drag.moved = true;
        if (delta < 0) delta = 0;
        offset.value = delta;
        maskOpacity.value = Math.max(0, 1 - Math.max(0, delta) / 280);
        scheduleOverlaySync();
        const elapsed = now - drag.lastTime;
        if (elapsed > 0) {
          const instantaneous = (event.clientY - drag.lastY) / elapsed;
          drag.velocity = drag.velocity * 0.6 + instantaneous * 0.4;
          drag.lastY = event.clientY;
          drag.lastTime = now;
        }
        event.preventDefault();
      }
      function endDrag() {
        if (!drag) return;
        const wasMoved = drag.moved;
        const velocity = drag.velocity;
        const delta = Math.max(0, offset.value);
        drag = null;
        dragging.value = false;
        if (!wasMoved) {
          requestClose();
          return;
        }
        const height = sheetRef.value ? sheetRef.value.offsetHeight : window.innerHeight * 0.5;
        if (delta > Math.min(140, height * 0.28) || velocity > 0.55) {
          requestClose();
        } else {
          offset.value = 0;
          maskOpacity.value = 1;
          trackOverlayMotion(260);
        }
      }
      function onMaskClick(event) {
        if (event.target === event.currentTarget) requestClose();
      }
      function onGrabberKeydown(event) {
        if (event.key === "Enter" || event.key === " ") requestClose();
      }
      onUnmounted(() => {
        if (closeTimer) clearTimeout(closeTimer);
        unlockBody();
        removeOverlay(requestClose);
      });
      return (_ctx, _cache) => {
        return shown.value ? (openBlock(), createElementBlock("div", {
          key: 0,
          class: "aicode-sheet-mask",
          role: "dialog",
          "aria-modal": "true",
          onClick: onMaskClick
        }, [
          createElementVNode(
            "div",
            {
              class: "aicode-sheet-scrim",
              style: normalizeStyle({ opacity: maskOpacity.value })
            },
            null,
            4
            /* STYLE */
          ),
          createElementVNode(
            "div",
            {
              ref_key: "sheetRef",
              ref: sheetRef,
              class: normalizeClass("aicode-sheet" + (dragging.value ? " aicode-sheet-dragging" : "")),
              style: normalizeStyle({ transform: "translate3d(0, " + offset.value + "px, 0)" })
            },
            [
              createElementVNode(
                "div",
                {
                  class: "aicode-sheet-grabber",
                  role: "button",
                  tabindex: "0",
                  "aria-label": "下拉关闭",
                  onPointerdown: startDrag,
                  onPointermove: moveDrag,
                  onPointerup: endDrag,
                  onPointercancel: endDrag,
                  onKeydown: onGrabberKeydown
                },
                [..._cache[0] || (_cache[0] = [
                  createElementVNode(
                    "div",
                    { class: "aicode-sheet-handle" },
                    null,
                    -1
                    /* CACHED */
                  )
                ])],
                32
                /* NEED_HYDRATION */
              ),
              createElementVNode(
                "div",
                {
                  class: "aicode-sheet-header",
                  onPointerdown: startDrag,
                  onPointermove: moveDrag,
                  onPointerup: endDrag,
                  onPointercancel: endDrag
                },
                [
                  createElementVNode(
                    "h2",
                    _hoisted_116,
                    toDisplayString(__props.title),
                    1
                    /* TEXT */
                  ),
                  createElementVNode("button", {
                    class: "aicode-icon-button",
                    type: "button",
                    "aria-label": "关闭",
                    onClick: requestClose
                  }, "×")
                ],
                32
                /* NEED_HYDRATION */
              ),
              createElementVNode("div", _hoisted_27, [
                renderSlot(_ctx.$slots, "default")
              ])
            ],
            6
            /* CLASS, STYLE */
          )
        ])) : createCommentVNode("v-if", true);
      };
    }
  });

  // src/aicode-ui/components/AicodeDialog.vue
  var _hoisted_117 = ["aria-labelledby", "aria-describedby"];
  var _hoisted_28 = {
    key: 1,
    class: "aicode-dialog-body"
  };
  var _hoisted_36 = { class: "aicode-dialog-actions" };
  var _hoisted_45 = ["disabled"];
  var nextDialogId = 0;
  var AicodeDialog_default = /* @__PURE__ */ defineComponent({
    ...{ name: "AicodeDialog", inheritAttrs: false },
    __name: "AicodeDialog",
    props: /* @__PURE__ */ mergeModels({
      title: { type: String, required: false, default: "" },
      message: { type: String, required: false, default: "" },
      confirmText: { type: String, required: false, default: "确定" },
      cancelText: { type: String, required: false, default: "取消" },
      confirmDisabled: { type: Boolean, required: false, default: false }
    }, {
      "modelValue": { type: Boolean, ...{ default: false } },
      "modelModifiers": {}
    }),
    emits: /* @__PURE__ */ mergeModels(["confirm", "cancel"], ["update:modelValue"]),
    setup(__props, { emit: __emit }) {
      const props = __props;
      const open = useModel(__props, "modelValue");
      const emit = __emit;
      const attrs = useAttrs();
      const slots = useSlots();
      const form = computed(() => !!slots.default);
      const dialogRef = ref(null);
      const titleId = "aicode-dialog-title-" + ++nextDialogId;
      const messageId = titleId + "-message";
      let previousFocus = null;
      let bodyLocked = false;
      let resizeObserver = null;
      function close() {
        open.value = false;
      }
      function cancel() {
        emit("cancel");
        close();
      }
      function confirm() {
        if (props.confirmDisabled) return;
        emit("confirm");
        close();
      }
      function dialogRect() {
        const el = dialogRef.value;
        if (!el) return null;
        const rect = el.getBoundingClientRect();
        return {
          left: rect.left,
          top: rect.top,
          width: rect.width,
          height: rect.height,
          topRadius: 28,
          bottomRadius: 28,
          coversBottom: false
        };
      }
      function release() {
        if (resizeObserver) {
          resizeObserver.disconnect();
          resizeObserver = null;
        }
        if (bodyLocked) {
          unlockOverlayScroll();
          bodyLocked = false;
        }
        removeOverlay(cancel);
        const dialog = dialogRef.value;
        const active = document.activeElement;
        if (dialog && active && dialog.contains(active)) {
          active.blur();
          if (previousFocus && previousFocus.isConnected) previousFocus.focus({ preventScroll: true });
        }
        previousFocus = null;
      }
      watch(open, (visible) => {
        if (!visible) {
          release();
          return;
        }
        previousFocus = document.activeElement;
        lockOverlayScroll();
        bodyLocked = true;
        pushOverlay(cancel, dialogRect);
        nextTick(() => {
          const dialog = dialogRef.value;
          if (!open.value || !dialog) return;
          if (window.ResizeObserver) {
            resizeObserver = new ResizeObserver(scheduleOverlaySync);
            resizeObserver.observe(dialog);
          }
          const target = dialog.querySelector("[autofocus]:not(:disabled)") || dialog;
          target.focus({ preventScroll: true });
          scheduleOverlaySync();
          trackOverlayMotion(180);
        });
      }, { immediate: true });
      onBeforeUnmount(release);
      function onKeydown(event) {
        const top = overlayStack[overlayStack.length - 1];
        if (!top || top.close !== cancel) return;
        if (event.key === "Escape") {
          event.preventDefault();
          event.stopPropagation();
          cancel();
        } else if (event.key === "Tab") {
          const dialog = dialogRef.value;
          if (!dialog) return;
          const focusable = dialog.querySelectorAll(
            'button:not(:disabled), input:not(:disabled), textarea:not(:disabled), select:not(:disabled), a[href], [tabindex="0"]'
          );
          const first = focusable[0];
          const last = focusable[focusable.length - 1];
          if (event.shiftKey && (document.activeElement === first || document.activeElement === dialog)) {
            event.preventDefault();
            last == null ? void 0 : last.focus();
          } else if (!event.shiftKey && (document.activeElement === last || document.activeElement === dialog)) {
            event.preventDefault();
            first == null ? void 0 : first.focus();
          }
        }
      }
      function onMaskClick(event) {
        if (event.target === event.currentTarget) cancel();
      }
      return (_ctx, _cache) => {
        return open.value ? (openBlock(), createBlock(Teleport, {
          key: 0,
          to: "body"
        }, [
          createElementVNode(
            "div",
            mergeProps({
              class: "aicode-dialog-mask",
              onClick: onMaskClick,
              onKeydown
            }, unref(attrs)),
            [
              createElementVNode("div", {
                ref_key: "dialogRef",
                ref: dialogRef,
                class: normalizeClass("aicode-dialog" + (form.value ? " aicode-dialog-form" : "")),
                role: "dialog",
                "aria-modal": "true",
                "aria-labelledby": __props.title ? titleId : void 0,
                "aria-describedby": __props.message ? messageId : void 0,
                tabindex: "-1"
              }, [
                __props.title ? (openBlock(), createElementBlock(
                  "h2",
                  {
                    key: 0,
                    id: titleId,
                    class: "aicode-dialog-title"
                  },
                  toDisplayString(__props.title),
                  1
                  /* TEXT */
                )) : createCommentVNode("v-if", true),
                __props.message || form.value ? (openBlock(), createElementBlock("div", _hoisted_28, [
                  __props.message ? (openBlock(), createElementBlock(
                    "p",
                    {
                      key: 0,
                      id: messageId,
                      class: "aicode-dialog-message"
                    },
                    toDisplayString(__props.message),
                    1
                    /* TEXT */
                  )) : createCommentVNode("v-if", true),
                  form.value ? renderSlot(_ctx.$slots, "default", {}, void 0, void 0, 1) : createCommentVNode("v-if", true)
                ])) : createCommentVNode("v-if", true),
                createElementVNode("div", _hoisted_36, [
                  createElementVNode(
                    "button",
                    {
                      class: "aicode-dialog-button",
                      type: "button",
                      onClick: cancel
                    },
                    toDisplayString(__props.cancelText),
                    1
                    /* TEXT */
                  ),
                  createElementVNode("button", {
                    class: "aicode-dialog-button",
                    type: "button",
                    disabled: __props.confirmDisabled,
                    onClick: confirm
                  }, toDisplayString(__props.confirmText), 9, _hoisted_45)
                ])
              ], 10, _hoisted_117)
            ],
            16
            /* FULL_PROPS */
          )
        ])) : createCommentVNode("v-if", true);
      };
    }
  });

  // src/aicode-ui/index.ts
  var components = {
    AicodeBadge: AicodeBadge_default,
    AicodeCard: AicodeCard_default,
    AicodeGroup: AicodeGroup_default,
    AicodeRow: AicodeRow_default,
    AicodeField: AicodeField_default,
    AicodeSegmented: AicodeSegmented_default,
    AicodeButton: AicodeButton_default,
    AicodeEmpty: AicodeEmpty_default,
    AicodeMarkdown: AicodeMarkdown_default,
    AicodeIconButton: AicodeIconButton_default,
    AicodeSwipeRow: AicodeSwipeRow_default,
    AicodeSwitch: AicodeSwitch_default,
    AicodeInput: AicodeInput_default,
    AicodeTextarea: AicodeTextarea_default,
    AicodeSelect: AicodeSelect_default,
    AicodeDivider: AicodeDivider_default,
    AicodeInfoRow: AicodeInfoRow_default,
    AicodeBottomSheet: AicodeBottomSheet_default,
    AicodeDialog: AicodeDialog_default
  };
  var AicodeUI = {
    install(app) {
      const target = app;
      Object.keys(components).forEach((name) => {
        target.component(name, components[name]);
      });
    },
    renderMarkdown,
    icons: ICONS,
    components
  };

  // src/aicode-ui/global.ts
  window.AicodeUI = AicodeUI;
})();
