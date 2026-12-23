//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-ledger/src/lib.rs
//! Crate：sxb-ledger
//!
//! 职责：
//!   定义跨语言共享的确定性复式账本合同，拥有账户代码、交易类别、状态、不可变分录、
//!   平衡交易、账户投影、提交与精确重放、账户分区哈希、完整快照和暂存原子批次接口。
//!   提交路径先校验交易状态、交易/幂等身份和单调 tick，再在私有候选上生成投影并拒绝负现金，
//!   全部通过后才一次性发布索引；失败候选不得留下部分提交。
//!   暂存路径把 PREPARED 候选与保存 generation、账户分区版本和全局 revision 绑定；候选对普通
//!   查询、投影和快照不可见，提交与丢弃对同一 token 必须幂等。
//!   跨 owner 原子批次可发布预构造的非账本 owner 回调；回调失败必须先恢复账本，再执行回调回滚，
//!   无法证明完整回滚时返回显式恢复必需状态。
//!
//! 输入与输出：
//!   输入均为拥有所有权的 Rust 交易、快照、分区版本和已准备能力。
//!   写操作返回 CommitResult、StagingResult、AtomicPublicationResult 或结构化 LedgerError。
//!   读操作返回不可变账户投影、交易列表、分区版本、小写 SHA-256 文本或完整 LedgerSnapshot。
//!   规范 JSON 和账本摘要必须逐字节匹配冻结兼容向量，包括字段顺序、可选值标记和整数宽度。
//!
//! 边界与不变量：
//!   全局交易身份和幂等身份跨账户唯一，账户 tick 不得倒退，借贷合计必须平衡。
//!   派生 cash-control 账户不可直接记账；终止哈希与结算现金流版本必须成对出现。
//!   账户投影只来自已提交交易，暂存候选不得改变已提交哈希、快照或查询结果。
//!   InMemoryLedger 和暂存 owner 不内建同步，宿主必须保证同一实例只有一个逻辑写线程。
//!   crate 不访问 JNI、游戏、UI、文件、存档回调或物理 StateStore generation 键。
//!   账本哈希是持久化状态身份，不是装饰性校验；字段、顺序或哨兵变化会使旧存档失配。
//!
//! 已知风险：
//!   物理 StateStore 载荷、活动根选择、ABI handle 和进程崩溃恢复仍位于 crate 外。
//!   跨 owner 回调只能恢复进程内预构造引用；宿主异常退出或存储失败仍需要外层恢复证据。
//!   当前摘要实现依赖受校验标识符和有界集合；生产解码入口仍必须执行显式长度和数量上限。
//!
//! 最近修改：2026-12-20 04:10:00 +08:00
//! SXB-RUST-FILE-HEADER:END

mod book;
mod codec;
mod contracts;
mod digest;
mod model;
mod snapshot;
mod staging;
mod text;

pub use book::{AccountBalance, AccountProjection, CommitResult, InMemoryLedger};
pub use codec::{
    decode_snapshot, decode_snapshot_binary, decode_transaction_binary, decode_transaction_json,
    encode_snapshot, encode_snapshot_binary, encode_transaction_binary, encode_transaction_json,
};
pub use contracts::{
    AccountCode, LedgerError, LedgerErrorCode, LedgerStatus, LedgerTransactionKind,
};
pub use digest::{digest_ledger_snapshot, LedgerDigestV1};
pub use model::{LedgerPosting, LedgerTransaction};
pub use snapshot::LedgerSnapshot;
pub use staging::{
    AtomicCommitResult, AtomicPublication, AtomicPublicationError, AtomicPublicationResult,
    AtomicPublicationStatus, AtomicTransactionRequest, InMemoryStagedLedger,
    LedgerPartitionVersion, StagingResult, StagingStatus, StagingToken,
};
