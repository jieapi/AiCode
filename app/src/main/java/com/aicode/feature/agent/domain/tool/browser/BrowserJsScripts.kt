package com.aicode.feature.agent.domain.tool.browser

import android.webkit.JavascriptInterface
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/** 选择器辅助函数，prepend 到所有需要选择器的 JS 中。支持 ref= / text= / text*= / role= / xpath= / CSS。 */
internal val selectorHelper: String = """
    function __resolveSelector(selector){
        if(selector.startsWith('ref=')){
            var id=selector.substring(4);
            var reg=window.__bicodeRefs||{};
            var el=reg[id];
            return (el && el.isConnected) ? el : null;
        }
        if(selector.startsWith('text=')){
            var t=selector.substring(5);
            var els=document.querySelectorAll('*');
            for(var i=els.length-1;i>=0;i--){
                var own=els[i].childNodes;
                for(var j=0;j<own.length;j++){
                    if(own[j].nodeType===3&&own[j].textContent.trim()===t)return els[i];
                }
            }
            for(var i=0;i<els.length;i++){
                if(els[i].textContent.trim()===t)return els[i];
            }
            return null;
        }
        if(selector.startsWith('text*=')){
            var t=selector.substring(6);
            var els=document.querySelectorAll('*');
            var best=null,bestLen=Infinity;
            for(var i=0;i<els.length;i++){
                var tag=els[i].tagName;
                if(tag==='HTML'||tag==='BODY'||tag==='HEAD'||tag==='SCRIPT'||tag==='STYLE')continue;
                var text=els[i].textContent||'';
                if(text.includes(t)&&text.length<bestLen){
                    best=els[i];bestLen=text.length;
                }
            }
            return best;
        }
        if(selector.startsWith('role=')){
            var m=selector.match(/^role=(\w+)(?:\[name="(.+)"\])?$/);
            if(!m)return null;
            var role=m[1],name=m[2];
            var els=document.querySelectorAll('[role="'+role+'"]');
            if(name){
                for(var i=0;i<els.length;i++){
                    if(els[i].textContent.includes(name))return els[i];
                }
                return null;
            }
            return els[0]||null;
        }
        if(selector.startsWith('xpath=')){
            var x=selector.substring(6);
            return document.evaluate(x,document,null,XPathResult.FIRST_ORDERED_NODE_TYPE,null).singleNodeValue;
        }
        return document.querySelector(selector);
    }
""".trimIndent()

internal const val NIGHT_STYLE_ID = "__bicode_night_css__"

/** 夜间压暗样式：页面顶层盖一层半透明黑色蒙版，保留原色、只降低亮度（不改色相、不影响 fixed 布局）。 */
internal const val NIGHT_CSS =
    "html::after{content:'';position:fixed;top:0;left:0;right:0;bottom:0;" +
        "pointer-events:none;z-index:2147483647;background:rgba(0,0,0,0.2)}"

/** 注入夜间模式：写入 color-scheme=dark，并对未自带深色的页面压暗。 */
internal fun nightModeOnScript(): String = """
    (function(){
        try {
            var meta = document.querySelector('meta[name="color-scheme"]');
            if (!meta) {
                meta = document.createElement('meta');
                meta.name = 'color-scheme';
                meta.content = 'dark';
                (document.head || document.documentElement).appendChild(meta);
            } else {
                meta.content = 'dark';
            }
            if (document.documentElement) {
                document.documentElement.style.colorScheme = 'dark';
            }
        } catch(e){}

        var bg = '';
        try {
            var el = document.body || document.documentElement;
            if (el) bg = window.getComputedStyle(el).backgroundColor;
        } catch(e){}

        function isDark(c) {
            if (!c || c === 'transparent' || c === 'rgba(0, 0, 0, 0)') return false;
            var m = c.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
            if (!m) return false;
            var r = parseInt(m[1]), g = parseInt(m[2]), b = parseInt(m[3]);
            return (0.299 * r + 0.587 * g + 0.114 * b) < 128;
        }

        var id = '$NIGHT_STYLE_ID';
        var styleEl = document.getElementById(id);

        if (isDark(bg)) {
            if (styleEl && styleEl.parentNode) styleEl.parentNode.removeChild(styleEl);
            return;
        }

        if (!styleEl) {
            styleEl = document.createElement('style');
            styleEl.id = id;
            styleEl.textContent = ${jsStringLiteral(NIGHT_CSS)};
            (document.head || document.documentElement).appendChild(styleEl);
        }
    })()
""".trimIndent()

/** 移除夜间模式：还原 color-scheme 并移除压暗蒙版。 */
internal fun nightModeOffScript(): String = """
    (function(){
        var id = '$NIGHT_STYLE_ID';
        var el = document.getElementById(id);
        if (el && el.parentNode) el.parentNode.removeChild(el);
        try {
            var meta = document.querySelector('meta[name="color-scheme"]');
            if (meta && meta.content === 'dark') meta.content = 'light';
            if (document.documentElement) document.documentElement.style.colorScheme = '';
        } catch(e){}
    })()
""".trimIndent()

internal class BrowserJsBridge(private val pendingJsCalls: ConcurrentHashMap<String, CompletableDeferred<String>>) {
    @JavascriptInterface
    fun resolve(callId: String, result: String) {
        pendingJsCalls.remove(callId)?.complete(result)
    }

    @JavascriptInterface
    fun reject(callId: String, error: String) {
        pendingJsCalls.remove(callId)?.completeExceptionally(RuntimeException(error))
    }
}

/** 注入 Eruda 调试工具；autoShow 为 true 时注入后直接打开面板。 */
internal fun erudaInjectScript(script: String, showCall: String): String = """
    (function() {
        if (window.eruda) {
            $showCall
            return;
        }
        try {
            $script
            window.eruda.init();
            $showCall
        } catch(e) {
            console.error('Failed to init Eruda', e);
        }
    })()
""".trimIndent()

internal val ERUDA_HIDE_SCRIPT: String = """
    (function() {
        if (window.eruda) {
            try {
                window.eruda.destroy();
            } catch(e) {
                try { window.eruda.hide(); } catch(_){}
            }
        }
    })()
""".trimIndent()

/** 包装用户脚本：async IIFE 执行后经 __browserBridge__ 回传 JSON 结果。 */
internal fun evaluateCallScript(callId: String, body: String): String = """
    (function(){
        var callId = ${jsStringLiteral(callId)};
        (async function(){
            $body
        })().then(function(r){
            var json;
            try { json = JSON.stringify(r !== undefined ? r : null); } catch(e) { json = JSON.stringify(String(r)); }
            __browserBridge__.resolve(callId, json);
        }).catch(function(e){
            __browserBridge__.reject(callId, (e && e.message) ? e.message : String(e));
        });
    })();
""".trimIndent()

/** 点击前置脚本：解析元素、滚动到视口中心并回传视口几何坐标。 */
internal fun clickPrepareScript(selector: String): String = """
    $selectorHelper
    (function(sel){
        var el = __resolveSelector(sel);
        if(!el) return JSON.stringify({matched:false});
        try {
            el.scrollIntoView({behavior:'instant',block:'center',inline:'center'});
        } catch(e){}
        var rect = el.getBoundingClientRect();
        var before = location.href;
        return JSON.stringify({
            matched: true,
            tag: el.tagName ? el.tagName.toLowerCase() : null,
            text: (el.textContent || '').trim().substring(0, 100),
            href: el.href || null,
            x: rect.left + rect.width / 2,
            y: rect.top + rect.height / 2,
            w: rect.width,
            h: rect.height,
            beforeUrl: before
        });
    })(${jsStringLiteral(selector)})
""".trimIndent()

/** 物理点击未生效时的事件回退脚本。 */
internal fun clickFallbackScript(selector: String): String = """
    $selectorHelper
    (function(sel){
        var el = __resolveSelector(sel);
        if(!el) return;
        var events = ['mouseover','mousedown','mouseup','click'];
        for(var i=0;i<events.length;i++){
            el.dispatchEvent(new MouseEvent(events[i],{
                view: window, bubbles: true, cancelable: true, buttons: 1
            }));
        }
    })(${jsStringLiteral(selector)})
""".trimIndent()

/** 填充输入框/文本域/下拉框。 */
internal fun fillScript(selector: String, value: String): String = """
    $selectorHelper
    (function(sel, val){
        var el = __resolveSelector(sel);
        if(!el) return JSON.stringify({matched:false});
        if(el.tagName === 'SELECT'){
            var opt = null;
            for(var i=0;i<el.options.length;i++){
                var o = el.options[i];
                if(o.value === val || (o.textContent||'').trim() === val){ opt = o; break; }
            }
            if(!opt) return JSON.stringify({matched:false, reason:'option-not-found'});
            el.value = opt.value;
            el.dispatchEvent(new Event('input', {bubbles:true}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
            return JSON.stringify({matched:true, tag:'select', value:el.value});
        }
        var setter = Object.getOwnPropertyDescriptor(
            window.HTMLInputElement.prototype, 'value'
        ) && Object.getOwnPropertyDescriptor(
            window.HTMLInputElement.prototype, 'value'
        ).set || (Object.getOwnPropertyDescriptor(
            window.HTMLTextAreaElement.prototype, 'value'
        ) && Object.getOwnPropertyDescriptor(
            window.HTMLTextAreaElement.prototype, 'value'
        ).set);
        if(setter){ setter.call(el, val); }
        else { el.value = val; }
        if(el._valueTracker){ el._valueTracker.setValue(''); }
        el.dispatchEvent(new Event('input', {bubbles:true}));
        el.dispatchEvent(new Event('change', {bubbles:true}));
        return JSON.stringify({
            matched: true,
            tag: el.tagName ? el.tagName.toLowerCase() : null,
            type: el.type || null,
            value: el.value
        });
    })(${jsStringLiteral(selector)}, ${jsStringLiteral(value)})
""".trimIndent()

/** 选择下拉选项。 */
internal fun selectOptionScript(selector: String, value: String): String = """
    $selectorHelper
    (function(sel, val){
        var el = __resolveSelector(sel);
        if(!el) return JSON.stringify({matched:false, reason:'not-found'});
        if(el.tagName !== 'SELECT') return JSON.stringify({matched:false, reason:'not-select'});
        var opt = null;
        for(var i=0;i<el.options.length;i++){
            var o = el.options[i];
            if(o.value === val || (o.textContent||'').trim() === val){ opt = o; break; }
        }
        if(!opt) return JSON.stringify({matched:false, reason:'option-not-found'});
        el.value = opt.value;
        el.dispatchEvent(new Event('input', {bubbles:true}));
        el.dispatchEvent(new Event('change', {bubbles:true}));
        return JSON.stringify({
            matched: true,
            tag: 'select',
            value: el.value,
            text: (opt.textContent||'').trim()
        });
    })(${jsStringLiteral(selector)}, ${jsStringLiteral(value)})
""".trimIndent()

/** 悬停元素。 */
internal fun hoverScript(selector: String): String = """
    $selectorHelper
    (function(sel){
        var el = __resolveSelector(sel);
        if(!el) return JSON.stringify({matched:false});
        var events = ['mouseenter','mouseover','mousemove'];
        for(var i=0;i<events.length;i++){
            el.dispatchEvent(new MouseEvent(events[i],{
                view: window, bubbles: true, cancelable: true
            }));
        }
        return JSON.stringify({
            matched: true,
            tag: el.tagName ? el.tagName.toLowerCase() : null,
            text: (el.textContent || '').trim().substring(0, 100)
        });
    })(${jsStringLiteral(selector)})
""".trimIndent()

/** 按键：按 keyMap 补全 keyCode/code 后派发键盘事件。 */
internal fun pressKeyScript(key: String): String = """
    (function(key){
        var keyMap = {
            'Enter': {key:'Enter',code:'Enter',keyCode:13},
            'Escape': {key:'Escape',code:'Escape',keyCode:27},
            'Tab': {key:'Tab',code:'Tab',keyCode:9},
            'ArrowUp': {key:'ArrowUp',code:'ArrowUp',keyCode:38},
            'ArrowDown': {key:'ArrowDown',code:'ArrowDown',keyCode:40},
            'ArrowLeft': {key:'ArrowLeft',code:'ArrowLeft',keyCode:37},
            'ArrowRight': {key:'ArrowRight',code:'ArrowRight',keyCode:39},
            'Backspace': {key:'Backspace',code:'Backspace',keyCode:8},
            'Delete': {key:'Delete',code:'Delete',keyCode:46},
            ' ': {key:' ',code:'Space',keyCode:32}
        };
        var k = keyMap[key] || {key:key,code:key,keyCode:key.charCodeAt(0)};
        var target = document.activeElement || document.body;
        ['keydown','keypress','keyup'].forEach(function(type){
            target.dispatchEvent(new KeyboardEvent(type, {
                key: k.key, code: k.code, keyCode: k.keyCode,
                bubbles: true, cancelable: true
            }));
        });
        return true;
    })(${jsStringLiteral(key)})
""".trimIndent()

/** 读取指定元素的文本，innerText 为空时回退到去脚本后的 textContent。 */
internal fun getTextBySelectorScript(selector: String): String = """
    $selectorHelper
    (function(){
        var el=__resolveSelector(${jsStringLiteral(selector)});
        if(!el) return '';
        var t=el.innerText;
        if(t&&t.trim())return t;
        var clone=el.cloneNode(true);
        var junk=clone.querySelectorAll('script,style,noscript,template');
        for(var i=0;i<junk.length;i++){junk[i].parentNode.removeChild(junk[i]);}
        return clone.textContent||'';
    })()
""".trimIndent()

internal val BODY_TEXT_SCRIPT = "(function(){return document.body?document.body.innerText:''})()"

internal fun getHtmlBySelectorScript(selector: String): String =
    "$selectorHelper\n(function(){var el=__resolveSelector(${jsStringLiteral(selector)});return el?el.outerHTML:''})()"

internal val DOCUMENT_HTML_SCRIPT = "(function(){return document.documentElement?document.documentElement.outerHTML:''})()"

/** 页面无障碍树骨架：收集可交互节点的 role/name/ref。 */
internal fun backboneScript(maxDepth: Int, maxNodes: Int): String = """
    (function(maxDepth, maxNodes){
        var SKIP = {SCRIPT:1, STYLE:1, NOSCRIPT:1, TEMPLATE:1, LINK:1, META:1, HEAD:1};
        var ROLE_BY_TAG = {
            A:'link', BUTTON:'button', TEXTAREA:'textbox', SELECT:'combobox', OPTION:'option',
            IMG:'img', H1:'heading', H2:'heading', H3:'heading', H4:'heading', H5:'heading', H6:'heading',
            UL:'list', OL:'list', LI:'listitem', DL:'list', DT:'term', DD:'definition',
            TABLE:'table', TR:'row', TD:'cell', TH:'columnheader',
            THEAD:'rowgroup', TBODY:'rowgroup', TFOOT:'rowgroup',
            NAV:'navigation', HEADER:'banner', FOOTER:'contentinfo', ASIDE:'complementary',
            MAIN:'main', FORM:'form', ARTICLE:'article', SECTION:'generic', DIALOG:'dialog',
            SUMMARY:'button', DETAILS:'group', FIGURE:'figure', FIGCAPTION:'caption',
            PROGRESS:'progressbar', P:'paragraph', BLOCKQUOTE:'blockquote',
            PRE:'code', CODE:'code', HR:'separator', IFRAME:'iframe',
            VIDEO:'video', AUDIO:'audio', OUTPUT:'status', TIME:'time'
        };
        var INPUT_ROLE = {
            text:'textbox', search:'searchbox', email:'textbox', tel:'textbox', url:'textbox',
            password:'textbox', number:'spinbutton', checkbox:'checkbox', radio:'radio',
            range:'slider', button:'button', submit:'button', reset:'button', file:'button', color:'button'
        };
        var CONTENT_NAME = {
            link:1, button:1, heading:1, cell:1, columnheader:1, rowheader:1, listitem:1,
            paragraph:1, menuitem:1, tab:1, option:1, term:1, definition:1, caption:1
        };
        var INTERACTIVE = {
            link:1, button:1, textbox:1, searchbox:1, checkbox:1, radio:1, combobox:1,
            slider:1, spinbutton:1, menuitem:1, tab:1, option:1, switch:1
        };
        var refs = {};
        var refCount = 0;
        var count = 0;
        var budgetHit = false;

        function norm(s){ return (s || '').replace(/\s+/g, ' ').trim(); }
        function roleOf(el){
            var explicit = el.getAttribute('role');
            if (explicit) { var r = explicit.trim().split(/\s+/)[0]; if (r) return r; }
            var tag = el.tagName;
            if (tag === 'INPUT') return INPUT_ROLE[(el.type || 'text').toLowerCase()] || 'textbox';
            return ROLE_BY_TAG[tag] || 'generic';
        }
        function isVisible(el){
            if (el.hidden) return false;
            if (el.getAttribute('aria-hidden') === 'true') return false;
            if (el.style && (el.style.display === 'none' || el.style.visibility === 'hidden')) return false;
            if (typeof el.checkVisibility === 'function') {
                try { return el.checkVisibility({ checkVisibilityCSS: true, checkOpacity: false }); } catch (e) {}
            }
            var cs = getComputedStyle(el);
            return cs.display !== 'none' && cs.visibility !== 'hidden';
        }
        function accessibleName(el, role){
            var lb = el.getAttribute('aria-labelledby');
            if (lb) {
                var parts = [];
                lb.trim().split(/\s+/).forEach(function(id){
                    var r = document.getElementById(id);
                    if (r) parts.push(r.textContent || '');
                });
                var byLabel = norm(parts.join(' '));
                if (byLabel) return byLabel;
            }
            var al = el.getAttribute('aria-label');
            if (al && norm(al)) return norm(al);
            var tag = el.tagName;
            if (tag === 'IMG') { var alt = el.getAttribute('alt'); if (alt && norm(alt)) return norm(alt); }
            if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') {
                var ph = el.getAttribute('placeholder');
                if (ph && norm(ph)) return norm(ph);
                if (el.id) {
                    var lab = document.querySelector('label[for="' + el.id + '"]');
                    if (lab && norm(lab.textContent)) return norm(lab.textContent);
                }
                if (el.value != null && norm(String(el.value))) return norm(String(el.value));
            }
            if (CONTENT_NAME[role]) { var t = norm(el.textContent); if (t) return t; }
            var ti = el.getAttribute('title');
            if (ti && norm(ti)) return norm(ti);
            if (el.childElementCount === 0) { var own = norm(el.textContent); if (own) return own; }
            return '';
        }
        function walk(el, depth){
            if (!el || !el.tagName) return [];
            var tag = el.tagName;
            if (SKIP[tag]) return [];
            if (!isVisible(el)) return [];
            var role = roleOf(el);
            if (depth > maxDepth) {
                return [{ role: role, truncated: true, childCount: el.children.length }];
            }
            if (count >= maxNodes) { budgetHit = true; return []; }
            var name = accessibleName(el, role);
            var kids = [];
            for (var i = 0; i < el.children.length; i++) {
                var sub = walk(el.children[i], depth + 1);
                for (var k = 0; k < sub.length; k++) kids.push(sub[k]);
            }
            if (role === 'generic' && !name) return kids;
            count++;
            var node = { role: role };
            if (name) node.name = name.substring(0, 200);
            if (role === 'generic' && el.childElementCount === 0) node.role = 'text';
            if (role === 'heading') { var lv = parseInt(tag.charAt(1), 10); if (lv) node.level = lv; }
            if (INTERACTIVE[role]) {
                refCount++;
                var ref = 'e' + refCount;
                refs[ref] = el;
                node.ref = ref;
            }
            if (el.getAttribute) {
                var href = el.getAttribute('href');
                if (href && (role === 'link' || role === 'menuitem' || role === 'tab')) node.url = href;
            }
            if ((tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT')
                && el.value != null && String(el.value)) node.value = String(el.value).substring(0, 200);
            if (tag === 'INPUT' && (el.type === 'checkbox' || el.type === 'radio')) node.checked = !!el.checked;
            else if (el.getAttribute('aria-checked')) node.checked = el.getAttribute('aria-checked') === 'true';
            if (el.getAttribute('aria-expanded')) node.expanded = el.getAttribute('aria-expanded') === 'true';
            if (el.disabled || el.getAttribute('aria-disabled') === 'true') node.disabled = true;
            if (kids.length) node.children = kids;
            return [node];
        }
        window.__bicodeRefs = refs;
        var out = { role: 'document' };
        var top = walk(document.body, 0);
        if (top.length) out.children = top;
        if (budgetHit) out.budgetExceeded = true;
        return JSON.stringify(out);
    })($maxDepth, $maxNodes)
""".trimIndent()

/** 轮询条件脚本：text= 精确匹配、text*= 包含匹配、其余按选择器解析。 */
internal fun waitTextScript(text: String): String =
    "var els=document.querySelectorAll('*');for(var i=0;i<els.length;i++){if(els[i].textContent.trim()===${jsStringLiteral(text)})return true;}return false;"

internal fun waitTextContainsScript(text: String): String =
    "return document.body&&document.body.innerText.includes(${jsStringLiteral(text)});"

internal fun waitSelectorScript(sel: String): String =
    "$selectorHelper\nreturn !!__resolveSelector(${jsStringLiteral(sel)});"

internal val DOCUMENT_TITLE_SCRIPT = "(function(){return document.title})()"

internal fun conditionWrapperScript(checkJs: String): String = "(function(){try{$checkJs}catch(e){return false}})()"

internal val DOM_STABLE_SIGNATURE_SCRIPT = "(function(){var b=document.body||document.documentElement;" +
    "return b?b.getElementsByTagName('*').length+':'+b.innerHTML.length:'0:0'})()"

internal val SCROLL_POSITION_BEFORE_SCRIPT = "(function(){return JSON.stringify({y:window.scrollY||0,x:window.scrollX||0})})()"

internal fun scrollByScript(x: Int?, y: Int?): String = "(function(){window.scrollBy(${x ?: 0}, ${y ?: 0});return true;})()"

internal fun scrollToElementScript(selector: String): String = """
    $selectorHelper
    (function(){var el=__resolveSelector(${jsStringLiteral(selector)});
    if(!el) return false;
    el.scrollIntoView({behavior:'smooth',block:'center'});
    return true;})()
""".trimIndent()

internal val SCROLL_TO_BOTTOM_SCRIPT = "(function(){window.scrollTo(0,document.body?document.body.scrollHeight:0);return true;})()"

internal val SCROLL_POSITION_AFTER_SCRIPT = "(function(){return JSON.stringify({y:window.scrollY||0,x:window.scrollX||0,atTop:(window.scrollY||0)===0,atBottom:(window.innerHeight+(window.scrollY||0))>=(document.body?document.body.scrollHeight:0)})})()"

internal val VIEWPORT_INFO_SCRIPT = "(function(){return JSON.stringify({w:window.innerWidth,h:window.innerHeight,dpr:window.devicePixelRatio||1,scrollY:window.scrollY||0,scrollHeight:document.body?document.body.scrollHeight:0})})()"

internal val CURRENT_HREF_SCRIPT = "(function(){return location.href})()"

/** 把任意字符串转成 JS 单引号字面量。 */
internal fun jsStringLiteral(s: String): String {
    val sb = StringBuilder("'")
    for (c in s) {
        when (c) {
            '\\' -> sb.append("\\\\")
            '\'' -> sb.append("\\'")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> sb.append(c)
        }
    }
    sb.append("'")
    return sb.toString()
}

/** 还原 WebView 回传的 JS 字符串字面量。 */
internal fun unescapeJsString(s: String?): String {
    if (s.isNullOrBlank()) return ""
    var result = s.trim()
    if (result.startsWith("\"") && result.endsWith("\"")) {
        result = result.substring(1, result.length - 1)
    }
    return result
        .replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t")
        .replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\")
}
