# sxb-incident-store

独立 incident 诊断包持久化核心，不直接接触生产存档、ABI、JNI、Java 或游戏宿主。
生产由 `sxb-application` 会话 owner 经 ABI144–147 组合，并由 Java 薄适配注入
`<saves>/common/sector_bourse/diagnostics/incidents` 绝对目录；核心只依赖注入文件系统端口。

## 存储提交

- 目录只使用固定索引 `incidents.idx`、派生名称的不可变包 `incident-<16 hex>.sxbi`、
  `incidents.idx.tmp` 与 `incident.tmp`。
- 每个包依次执行临时写入、文件同步、临时回读、rename、目录同步、最终回读，随后索引执行
  相同提交步骤。索引完整发布后才更新内存记录，再删除数量/字节配额淘汰的旧包。
- 存在已提交索引时，恢复会清理固定临时文件和未被索引引用的包，并校验索引尾 SHA-256、
  每条文件 SHA-256、长度与 `sxb-incident::validate_offline`；缺失或损坏 fail closed。
- 索引缺失但目录仍有派生包文件时无法区分未提交孤儿与已提交数据丢失，返回
  `IndexMissingWithPackages` 并保留全部包文件，不静默清理。

## 容量与失败

- `StorePolicy` 的固定数量/字节是诊断存储配额，只影响历史保留；单个包超出总配额时返回
  `PackageExceedsQuota`，绝不截断。
- 磁盘满、只读、写入、同步、回读、rename、目录同步和轮转删除都保留操作阶段返回
  `StoreError`；失败路径不递归写诊断，避免二次异常覆盖主错误。
- `FileSystem` 端口拆分每一步，内存 fake 用于逐步骤故障和崩溃点注入；`StdFileSystem`
  由生产诊断 owner 注入专用目录，也在独立临时目录验证真实系统调用。
- 故障矩阵还覆盖根目录或既有目录不可写、磁盘满与轮转删除持续失败不增长、高频轮转和关键
  业务边界提交后每一下一次文件系统调用处硬崩；重开只接受完整旧提交或完整新提交，并校验
  最后成功落盘记录对应状态。
