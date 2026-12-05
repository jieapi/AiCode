package com.aicode.feature.editor.domain

/**
 * 各 TextMate scope 的内置补全词表。
 *
 * 这里只放语言关键字与常用全局名；当前文档里的标识符由 sora 的 TextMate 分析器收集，
 * 插件词表由 [com.aicode.feature.editor.domain.PluginCompletionRegistry] 合并。
 */
object EditorCompletions {

    private val KOTLIN = words(
        "abstract", "actual", "annotation", "as", "break", "by", "catch", "class", "companion",
        "const", "constructor", "continue", "crossinline", "data", "delegate", "do", "dynamic",
        "else", "enum", "expect", "external", "false", "field", "file", "final", "finally", "for",
        "fun", "get", "if", "import", "in", "infix", "init", "inline", "inner", "interface",
        "internal", "is", "lateinit", "noinline", "null", "object", "open", "operator", "out",
        "override", "package", "param", "private", "property", "protected", "public", "reified",
        "return", "sealed", "set", "super", "suspend", "tailrec", "this", "throw", "true", "try",
        "typealias", "val", "var", "vararg", "when", "where", "while"
    )

    private val JAVA = words(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
        "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
        "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
        "interface", "long", "native", "new", "null", "package", "private", "protected", "public",
        "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
        "throw", "throws", "transient", "true", "false", "try", "void", "volatile", "while"
    )

    private val PYTHON = words(
        "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
        "continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
        "if", "import", "in", "is", "lambda", "match", "case", "nonlocal", "not", "or", "pass",
        "raise", "return", "try", "while", "with", "yield", "self", "print", "len", "range",
        "str", "int", "float", "list", "dict", "set", "tuple", "super", "enumerate", "zip",
        "open", "isinstance", "type", "Exception"
    )

    private val JAVASCRIPT = words(
        "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger",
        "default", "delete", "do", "else", "export", "extends", "false", "finally", "for",
        "function", "if", "import", "in", "instanceof", "let", "new", "null", "return", "static",
        "super", "switch", "this", "throw", "true", "try", "typeof", "undefined", "var", "void",
        "while", "with", "yield", "get", "set", "of", "from", "as"
    )

    private val TYPESCRIPT = JAVASCRIPT + words(
        "abstract", "any", "bigint", "boolean", "declare", "enum", "implements", "infer",
        "interface", "keyof", "namespace", "never", "number", "object", "override", "private",
        "protected", "public", "readonly", "satisfies", "string", "symbol", "type", "unknown"
    )

    private val SHELL = words(
        "alias", "break", "case", "cd", "continue", "do", "done", "echo", "elif", "else",
        "esac", "exit", "export", "fi", "for", "function", "if", "in", "local", "printf", "read",
        "readonly", "return", "select", "set", "shift", "source", "then", "unset", "until", "while"
    )

    private val GO = words(
        "append", "break", "cap", "case", "chan", "close", "const", "continue", "copy", "default",
        "defer", "delete", "else", "fallthrough", "false", "for", "func", "go", "goto", "if",
        "import", "interface", "iota", "len", "make", "map", "new", "nil", "package", "panic",
        "range", "recover", "return", "select", "struct", "switch", "true", "type", "var"
    )

    private val RUST = words(
        "Self", "Some", "None", "Ok", "Err", "String", "Vec", "Option", "Result", "Box", "Rc",
        "Arc", "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else",
        "enum", "extern", "false", "fn", "for", "if", "impl", "in", "let", "loop", "match",
        "mod", "move", "mut", "pub", "ref", "return", "self", "static", "struct", "super",
        "trait", "true", "type", "unsafe", "use", "where", "while", "yield"
    )

    private val C = words(
        "auto", "break", "case", "char", "const", "continue", "default", "do", "double", "else",
        "enum", "extern", "false", "float", "for", "goto", "if", "inline", "int", "long",
        "register", "restrict", "return", "short", "signed", "sizeof", "static", "struct",
        "switch", "typedef", "union", "unsigned", "void", "volatile", "while", "NULL", "true",
        "false"
    )

    private val CPP = C + words(
        "alignas", "alignof", "bool", "catch", "class", "constexpr", "const_cast", "decltype",
        "delete", "explicit", "export", "friend", "mutable", "namespace", "new", "noexcept",
        "nullptr", "operator", "override", "private", "protected", "public", "reinterpret_cast",
        "static_assert", "static_cast", "template", "this", "throw", "try", "typeid", "typename",
        "using", "virtual", "final", "auto"
    )

    private val CSS = words(
        "absolute", "align-items", "animation", "background", "background-color", "border",
        "bottom", "box-shadow", "color", "content", "cursor", "display", "flex", "fixed", "font",
        "font-family", "font-size", "font-weight", "grid", "height", "important", "inline",
        "justify-content", "left", "line-height", "margin", "max-height", "max-width", "media",
        "min-height", "min-width", "none", "opacity", "overflow", "padding", "position",
        "relative", "right", "sticky", "text-align", "top", "transform", "transition", "width",
        "z-index", "keyframes", "import"
    )

    private val PHP = words(
        "abstract", "and", "array", "as", "break", "callable", "case", "catch", "class", "clone",
        "const", "continue", "declare", "default", "die", "do", "echo", "else", "elseif", "empty",
        "enddeclare", "endfor", "endforeach", "endif", "endswitch", "endwhile", "eval", "exit",
        "extends", "final", "finally", "fn", "for", "foreach", "function", "global", "goto",
        "if", "implements", "include", "include_once", "instanceof", "insteadof", "interface",
        "isset", "list", "match", "namespace", "new", "null", "or", "print", "private",
        "protected", "public", "readonly", "require", "require_once", "return", "static",
        "switch", "throw", "trait", "true", "false", "try", "unset", "use", "var", "while", "yield"
    )

    private val LUA = words(
        "and", "break", "do", "else", "elseif", "end", "false", "for", "function", "goto", "if",
        "in", "local", "nil", "not", "or", "repeat", "return", "then", "true", "until", "while",
        "self", "require", "pairs", "ipairs", "print", "type", "tostring", "tonumber"
    )

    private val HTML = words(
        "html", "head", "body", "div", "span", "a", "p", "img", "ul", "ol", "li", "table",
        "thead", "tbody", "tr", "td", "th", "input", "button", "form", "label", "select",
        "option", "textarea", "script", "style", "link", "meta", "title", "h1", "h2", "h3",
        "h4", "h5", "h6", "class", "id", "href", "src", "alt", "rel", "type", "name", "value"
    )

    private val JSON = words("true", "false", "null")
    private val YAML = words("true", "false", "null", "yes", "no", "on", "off")

    private val BY_SCOPE = mapOf(
        "source.kotlin" to KOTLIN,
        "source.java" to JAVA,
        "source.python" to PYTHON,
        "source.js" to JAVASCRIPT,
        "source.ts" to TYPESCRIPT,
        "source.tsx" to TYPESCRIPT,
        "source.json" to JSON,
        "source.json.comments" to JSON,
        "source.yaml" to YAML,
        "source.shell" to SHELL,
        "source.go" to GO,
        "source.rust" to RUST,
        "source.c" to C,
        "source.cpp" to CPP,
        "source.css" to CSS,
        "source.php" to PHP,
        "source.lua" to LUA,
        "text.html.basic" to HTML
    )

    /** 内置关键字；未收录的语言返回空表。 */
    fun wordsFor(scopeName: String?): List<String> =
        scopeName?.let(BY_SCOPE::get).orEmpty()

    /** 去重并丢弃空白词，保持声明顺序。 */
    private fun words(vararg values: String): List<String> = values.distinct()
}