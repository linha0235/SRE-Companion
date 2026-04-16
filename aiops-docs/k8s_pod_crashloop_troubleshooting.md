# Kubernetes Pod CrashLoopBackOff 排障手册

## 适用场景
- Pod 状态持续为 `CrashLoopBackOff`
- 应用在启动后 10-60 秒内反复退出

## 快速定位步骤
1. 查看最近一次退出原因
   - `kubectl describe pod <pod> -n <ns>`
   - 重点看 `Last State`、`Exit Code`、`Reason`
2. 查看容器日志
   - `kubectl logs <pod> -n <ns> --previous`
3. 检查启动探针/存活探针
   - 探针路径、端口、初始延时是否合理
4. 检查配置注入
   - `ConfigMap`/`Secret` 是否缺失或键名错误
5. 检查资源限制
   - 关注 `OOMKilled`、`cpu throttling`

## 常见根因
- 环境变量缺失导致应用启动失败
- 数据库连接超时，重试策略不当
- 依赖服务地址写死，跨环境不可用
- JVM 参数过大导致 OOM
- 探针过早触发，应用尚未完成初始化

## 修复建议
- 将 `readinessProbe.initialDelaySeconds` 适当调大
- 为外部依赖增加指数退避重试
- 调整 `resources.requests/limits`
- 把关键启动参数纳入发布前检查清单

## 验证标准
- Pod 在 10 分钟内不再重启
- 错误日志明显下降
- SLO 指标恢复到基线范围

