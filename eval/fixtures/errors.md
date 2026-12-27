# 常见错误码与排查

## ERR_AIFRAG_4021
错误码 ERR_AIFRAG_4021 表示 Embedding 服务返回 HTTP 429 请求过多，需要做有限次数的指数退避重试 【F22】。

## ERR_AIFRAG_5003
错误码 ERR_AIFRAG_5003 表示向量维度不匹配：写入或查询向量的维度与知识库配置不一致 【F23】。

## ParentDeduplicator
ParentDeduplicator 根据 parent_chunk_id 对命中的子切片去重，同一个父切片只占用一个上下文槽位 【F24】。
