# 父子切片

## 切片大小
父切片的初始目标约为 800 到 1200 Tokens 【F10】。
子切片约为 200 到 350 Tokens 【F11】，子切片以 10% 到 15% 的重叠比例滑动切分 【F12】。

## 结构与去重
Markdown 按标题层级切分，并在 metadata 中保存 headingPath 【F13】。
每个切片在 doc_id 加 chunk_index 上有唯一约束 【F13】。
切片通过 doc_id 和 parent_chunk_id 关联父子关系；检索命中子切片后按 parent_chunk_id 去重，避免同一个父切片重复占用上下文。
