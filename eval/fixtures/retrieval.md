# 混合检索参数

## HNSW 索引
向量索引使用 pgvector 的 HNSW，余弦距离操作符类为 vector_cosine_ops，初始参数 m = 16、ef_construction = 64 【F06】。
查询时 hnsw.ef_search 初始设为 100。

## 迭代扫描
在带知识库过滤条件的 HNSW 查询中，使用 hnsw.iterative_scan = relaxed_order 降低漏召回风险；该参数需要 pgvector 0.8.0 或更高版本 【F07】。

## RRF 融合
倒数排名融合 RRF 的常数 k 取 60 【F09】。
向量召回与关键词召回各取 Top 20，经 RRF 融合后取 Top 15 【F09】。
RRF 只使用排名，不直接相加向量相似度和 trigram 相似度。

## 关键词召回
pg_trgm 关键词分支主要补足专有名词、类名、代码符号和报错码，不应被视为通用中文全文检索方案 【F08】。
