# 部署与运行

## 端口配置
AIFRAG 后端默认监听 8080 端口 【F01】。
如果 8080 被占用，可以通过环境变量 SERVER_PORT 覆盖监听端口 【F02】。

## 健康检查
Spring Boot Actuator 暴露的健康检查路径是 /actuator/health 【F03】。
健康检查只返回 UP、DOWN 等摘要信息，不展示数据库密码等敏感细节。

## 流式输出
对话接口使用 Spring MVC 的 SseEmitter，以 POST 加 text/event-stream 的方式推送事件 【F04】。
部署在 Nginx 反向代理之后时，需要设置 X-Accel-Buffering: no 并关闭 proxy_buffering，避免 SSE 响应被代理缓冲 【F05】。
