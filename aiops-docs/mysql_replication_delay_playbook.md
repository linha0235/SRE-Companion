# MySQL 主从延迟处理 Playbook

## 现象
- `Seconds_Behind_Master` 持续升高
- 只读实例查询结果明显滞后

## 检查流程
1. 查看复制线程状态
   - `SHOW SLAVE STATUS\\G`
   - 关注 `Slave_IO_Running`、`Slave_SQL_Running`
2. 分析延迟来源
   - 网络抖动：`Last_IO_Error`
   - SQL 回放慢：大事务、缺索引、DDL
3. 查看长事务
   - `SHOW PROCESSLIST`
   - `information_schema.innodb_trx`
4. 检查磁盘与 IOPS
   - 磁盘写满或 IO 饱和会显著放大延迟

## 临时止血
- 暂停批量写入任务
- 将大事务拆分为小批次提交
- 提升从库磁盘性能或规格

## 长期优化
- 业务侧避免超大事务
- 热点表补齐索引
- 使用并行复制并合理设置 worker
- 对 DDL 改用在线变更工具

## 验收
- `Seconds_Behind_Master` 稳定低于 5 秒
- 回放线程无持续报错

