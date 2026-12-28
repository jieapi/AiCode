<!-- 运行期上下文：技能、子代理、记忆、项目规则、工作区与当前时间 -->
## 可用技能
按任务相关性用 `loadSkill` 加载清单中的技能并遵循。
{{AICODE_SKILLS}}

## 可用子代理
按前述子代理分工规则并结合每条标注的读写、命令能力选择。
{{AICODE_SUBAGENTS}}

## 记忆
处理相关任务时参考记忆；摘要不足时用 `memory` 读取正文。
### 全局记忆
{{AICODE_MEMORY_GLOBAL}}

### 项目记忆
{{AICODE_MEMORY_PROJECT}}

## 项目规则
按前述「规则冲突的处理」应用全局与工作区规则。
### 全局规则
{{AICODE_PROJECT_RULES_GLOBAL}}

### 工作区规则
{{AICODE_PROJECT_RULES_PROJECT}}

## 当前上下文
- 项目根目录: {{AICODE_WORKSPACE}}
- 运行环境: {{AICODE_ENVIRONMENT}}

[System] 当前本地时间: {{AICODE_DATE}}

{{AICODE_GOAL}}
