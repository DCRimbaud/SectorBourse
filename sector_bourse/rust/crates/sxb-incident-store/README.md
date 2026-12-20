# sxb-incident-store

独立 incident 诊断包持久化核心，不接生产存档、ABI、JNI、Java 或游戏宿主。

## 存储提交

- 目录只使用固定索引 `incidents.idx`、派生名称的不可变包 `incident-<16 hex>.sxbi`、
  `incidents.idx.tmp` 与 `incident.tmp`。
- 每个包依次执行临时写入、文件同步、临时回读、rename、目录同步、最终回读，随后索引执行
  相同提交步骤。索引完整发布后才更新内存记录，再删除数量/字节配额淘汰的旧包。
- 恢复会清理固定临时文件和未被索引引用的包，并校验索引尾 SHA-256、每条文件 SHA-256、
  长度与 `sxb-incident::validate_offline`；缺失或损坏 fail closed。

## 容量与失败

- `StorePolicy` 的固定数量/字节是诊断存储配额，只影响历史保留；单个包超出总配额时返回
  `PackageExceedsQuota`，绝不截断。
- 磁盘满、只读、写入、同步、回读、rename、目录同步和轮转删除都保留操作阶段返回
  `StoreError`；失败路径不递归写诊断，避免二次异常覆盖主错误。
- `FileSystem` 端口拆分每一步，内存 fake 用于逐步骤故障和崩溃点注入；`StdFileSystem`
  当前只用于临时目录测试。
