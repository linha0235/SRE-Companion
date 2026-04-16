# Nginx 502 Bad Gateway 根因分析指南

## 常见触发点
- 上游服务不可达（端口未监听、Pod 不健康）
- 上游响应超时
- Nginx 与上游协议不匹配（HTTP/HTTPS）

## 排查步骤
1. 查看 Nginx 错误日志
   - 关注 `connect() failed`、`upstream timed out`
2. 检查 upstream 健康
   - 直接 `curl` 上游地址确认可用性
3. 检查超时配置
   - `proxy_connect_timeout`
   - `proxy_read_timeout`
4. 核对反向代理协议
   - `proxy_pass` 与 upstream 实际协议一致

## 修复动作
- 上游扩容并开启连接复用
- 延长读取超时时间（结合 SLA）
- 增加重试策略与熔断保护

## 防复发
- 为 502 建立告警与自动化诊断剧本
- 发布前进行依赖可达性探测

