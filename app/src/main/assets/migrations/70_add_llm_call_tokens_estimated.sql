-- 上游未返回用量时，输入/输出 token 可能由本地估算兜底；该标记用于区分实测与估算。
ALTER TABLE `llm_call_records` ADD COLUMN `tokensEstimated` INTEGER NOT NULL DEFAULT 0;
