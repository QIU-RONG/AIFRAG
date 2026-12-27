# 配置项默认值

## Embedding 与上传
Embedding 调用失败时最多尝试 4 次，初始退避 1000 毫秒，并按指数增长 【F32】。
上传文件大小默认上限是 10 MB，即 10485760 字节 【F33】。
上传接口只允许 .md、.markdown、.txt 扩展名的 UTF-8 文本文件 【F34】。

## JWT 与模型
未设置 KB_JWT_SECRET 时，服务会为本次进程生成随机临时 JWT 签名密钥，重启后旧 token 失效 【F35】。
环境变量 KB_CHAT_REASONING_EFFORT 设为 none 可以关闭 Qwen/Ollama 的思考模式 【F36】。
KB_EVAL_ENABLED 默认是 false；只有设为 true 才启用 /api/eval/retrieve 评测接口 【F37】。
KB_TOMCAT_BASEDIR 的默认值是 ./data/tomcat，用于存放 Tomcat 上传临时目录与工作目录 【F38】。

## 检索与评测
KB_RETRIEVAL_MODE 的默认值是 hybrid，支持 vector、hybrid、hybrid-rerank 三种取值 【F39】。
KB_EVIDENCE_MODE 的默认值是 hybrid 【F40】。
Redis 对话窗口默认保留 12 条消息，memory-ttl-hours 默认 24 小时 【F41】。
