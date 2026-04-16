# Redis 内存碎片率优化手册

## 关键指标
- `mem_fragmentation_ratio`
- `used_memory`
- `used_memory_rss`

## 经验阈值
- `mem_fragmentation_ratio > 1.5` 且持续 30 分钟以上，需要关注

## 排查方向
1. 是否存在大量 key 频繁创建和删除
2. 大 key 或 hash/list 不均匀增长
3. Redis 版本及内存分配器参数

## 优化措施
- 开启主动碎片整理（active defrag）
- 业务侧减少短生命周期 key 抖动
- 大 key 拆分，控制 value 大小
- 在低峰窗口重启实例（最后手段）

## 风险说明
- active defrag 会带来额外 CPU 开销
- 重启前必须确认主从与持久化策略

## 验收目标
- 碎片率回落到 1.1-1.3 区间
- 请求延迟无明显劣化

