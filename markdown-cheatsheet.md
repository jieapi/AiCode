# Markdown 语法速查表

一份常用 Markdown 语法的快速参考，可直接复制使用。

## 标题

```markdown
# 一级标题
## 二级标题
### 三级标题
#### 四级标题
```

## 文本样式

```markdown
**粗体**
*斜体*
~~删除线~~
`行内代码`
```

显示效果：**粗体**、*斜体*、~~删除线~~、`行内代码`

## 列表

无序列表使用 `-`、`*` 或 `+`：

```markdown
- 第一项
- 第二项
  - 嵌套项
```

有序列表使用数字：

```markdown
1. 第一步
2. 第二步
3. 第三步
```

任务列表：

```markdown
- [x] 已完成
- [ ] 未完成
```

## 链接与图片

```markdown
[链接文字](https://example.com)
![图片替代文字](https://example.com/image.png)
```

## 引用

```markdown
> 这是一段引用。
>
> 引用可以有多段。
```

## 代码块

使用三个反引号，并可标注语言以启用高亮：

````markdown
```kotlin
fun main() {
    println("Hello, Markdown!")
}
```
````

## 表格

```markdown
| 列一 | 列二 | 列三 |
| --- | :---: | ---: |
| 左对齐 | 居中 | 右对齐 |
| 内容 | 内容 | 内容 |
```

## 分隔线

```markdown
---
```

## 转义字符

在特殊字符前加反斜杠可将其显示为普通字符：

```markdown
\* 不是斜体 \*
```

## 内嵌 HTML

Markdown 允许直接写入 HTML，用于实现标准语法不支持的排版：

```markdown
<details>
  <summary>点击展开</summary>
  折叠的内容写在这里。
</details>
```

## 脚注

```markdown
这里有一个脚注[^1]。

[^1]: 脚注的正文。
```
