# 故障排查

## 启动与权限
### JWT 密钥长度
如果 KB_JWT_SECRET 少于 32 字节，服务启动会失败并抛出 IllegalStateException 【F42】。

### Embedding 维度不匹配
Embedding 维度不匹配时文档任务会失败，error_msg 中包含“维度不匹配”提示 【F43】。

### 跨用户访问
跨用户访问别人的知识库或文档会返回 404，不暴露资源是否存在 【F44】。

## SSE 与消息
### 首个事件名
POST SSE 的第一个事件名是 citations，随后才是 delta 和 done，失败时发送 error 【F45】。

### 取消生成
取消生成后消息状态为 cancelled，半截内容会保存，usage 统计可能为空 【F46】。

### 重新解析接口
重新解析文档使用接口 POST /api/documents/{id}/reparse 【F47】。

### 人工重试接口
自动重试达到上限后需要人工调用 POST /api/documents/{id}/retry 【F48】。

## 检索配置
### Reranker 未配置
未配置 Reranker 时，返回的 rerankApplied 为 false，并保持 RRF 顺序 【F49】。

### 父切片数量上限
系统默认最多选取 4 个父切片进入上下文，对应 max-parents 的默认值 【F50】。

### SSE 事件顺序
SSE 事件正常顺序是 citations、delta、done；失败时发送 error 事件 【F51】。
