//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-risk/src/margin_capacity_book.rs
//! Crate：sxb-risk
//!
//! 职责：
//!   为一个 live runtime 的多个账户管理影子保证金容量 journal，并冻结统一的保存代、风险策略、
//!   账户上限和稳定账户排序。
//!
//! 边界与不变量：
//!   每个账户最多一个 journal；所有 journal 必须属于同一 generation、policyId 和 policyHash；
//!   命令先在账户 journal 的克隆上校验，成功后才替换 registry。该类不执行订单、账本、现金或物理 I/O。
//!
//! 已知风险：
//!   当前已嵌入 live canonical snapshot，但尚未接入 typed ABI 或 Stage 4 订单入口；账户上限是
//!   运行时保护，不代表经济系统只能存在这些账户。
//!
//! 最近修改：2026-12-07 22:35:00 +08:00
//! SXB-RUST-FILE-HEADER:END
//! 多账户影子保证金容量 registry。

use std::collections::BTreeMap;

use sxb_types::{GenerationId, Money};

use crate::{
    MarginCapacityEntryV1, MarginCapacityJournalError, MarginCapacityJournalErrorCode,
    MarginCapacityJournalV1, MarginCapacityReserveResultV1, MarginCapacitySettleResultV1,
    MarginCapacitySnapshotV1, ReserveRequestV1, SettleCommandV1, StockRiskPolicyV1,
    StockRiskSnapshotV1,
};

/// 单个运行时允许维护的账户 journal 上限。
pub const MAX_MARGIN_CAPACITY_ACCOUNTS_V1: usize = 1024;

/// 一个保存代和风险策略下的多账户影子保证金容量 registry。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarginCapacityBookV1 {
    generation_id: GenerationId,
    policy: StockRiskPolicyV1,
    journals: BTreeMap<String, MarginCapacityJournalV1>,
}

impl MarginCapacityBookV1 {
    /// 创建空 registry，并冻结唯一的 generation 和风险策略。
    pub fn new(
        generation_id: GenerationId,
        policy: StockRiskPolicyV1,
    ) -> Result<Self, MarginCapacityJournalError> {
        Ok(Self {
            generation_id,
            policy,
            journals: BTreeMap::new(),
        })
    }

    /// 从规范账户快照恢复 registry，并验证全部绑定和唯一性。
    pub fn from_snapshots(
        generation_id: GenerationId,
        policy: StockRiskPolicyV1,
        snapshots: Vec<MarginCapacitySnapshotV1>,
    ) -> Result<Self, MarginCapacityJournalError> {
        if snapshots.len() > MAX_MARGIN_CAPACITY_ACCOUNTS_V1 {
            return Err(error(
                MarginCapacityJournalErrorCode::AccountLimitExceeded,
                "snapshots.length",
            ));
        }
        let mut journals = BTreeMap::new();
        for snapshot in snapshots {
            if snapshot.generation_id() != generation_id {
                return Err(error(
                    MarginCapacityJournalErrorCode::GenerationMismatch,
                    "snapshot.generationId",
                ));
            }
            if snapshot.risk_policy_id() != policy.policy_id()
                || snapshot.risk_policy_hash() != policy.policy_hash()
            {
                return Err(error(
                    MarginCapacityJournalErrorCode::PolicyMismatch,
                    "snapshot.policy",
                ));
            }
            let account_id = snapshot.account_id().to_owned();
            let journal = MarginCapacityJournalV1::from_snapshot(snapshot)?;
            if journals.insert(account_id.clone(), journal).is_some() {
                return Err(error(
                    MarginCapacityJournalErrorCode::DuplicateAccount,
                    "snapshot.accountId",
                ));
            }
        }
        Ok(Self {
            generation_id,
            policy,
            journals,
        })
    }

    /// 返回绑定保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回绑定风险策略。
    #[must_use]
    pub const fn policy(&self) -> &StockRiskPolicyV1 {
        &self.policy
    }

    /// 返回按账户 ID 排序的不可变 journal map。
    #[must_use]
    pub const fn journals(&self) -> &BTreeMap<String, MarginCapacityJournalV1> {
        &self.journals
    }

    /// 返回指定账户的 journal。
    #[must_use]
    pub fn journal(&self, account_id: &str) -> Option<&MarginCapacityJournalV1> {
        self.journals.get(account_id)
    }

    /// 返回指定账户仍占用的容量；不存在 journal 时为零。
    pub fn total_held(&self, account_id: &str) -> Money {
        self.journal(account_id)
            .map_or_else(Money::zero, MarginCapacityJournalV1::total_held)
    }

    /// 为一个账户预占风险容量，成功后才发布 registry 变更。
    pub fn reserve(
        &mut self,
        account_id: &str,
        request: &ReserveRequestV1,
        snapshot: &StockRiskSnapshotV1,
    ) -> Result<MarginCapacityReserveResultV1, MarginCapacityJournalError> {
        if let Some(result) = self.reserve_replay(account_id, request)? {
            return Ok(result);
        }
        if snapshot.account_id() != account_id {
            return Err(error(
                MarginCapacityJournalErrorCode::AccountMismatch,
                "snapshot.accountId",
            ));
        }
        let mut candidate = match self.journals.get(account_id) {
            Some(journal) => journal.clone(),
            None => {
                if self.journals.len() >= MAX_MARGIN_CAPACITY_ACCOUNTS_V1 {
                    return Err(error(
                        MarginCapacityJournalErrorCode::AccountLimitExceeded,
                        "journals.length",
                    ));
                }
                MarginCapacityJournalV1::new_for_policy(
                    account_id.to_owned(),
                    self.generation_id,
                    &self.policy,
                )?
            }
        };
        let result = candidate.reserve(request, snapshot)?;
        self.journals.insert(account_id.to_owned(), candidate);
        Ok(result)
    }

    /// 查询账户 scoped reserve 命令的精确持久化重放结果。
    ///
    /// 该查询不读取风险快照；未知账户或未知命令返回 `None`。命令 ID 冲突仍 fail closed。
    pub fn reserve_replay(
        &self,
        account_id: &str,
        request: &ReserveRequestV1,
    ) -> Result<Option<MarginCapacityReserveResultV1>, MarginCapacityJournalError> {
        self.journals
            .get(account_id)
            .map_or(Ok(None), |journal| journal.reserve_replay(request))
    }

    /// 结算指定账户的容量预占，成功后才发布 registry 变更。
    pub fn settle(
        &mut self,
        account_id: &str,
        command: &SettleCommandV1,
    ) -> Result<MarginCapacitySettleResultV1, MarginCapacityJournalError> {
        let Some(journal) = self.journals.get(account_id) else {
            return Err(error(
                MarginCapacityJournalErrorCode::EntryNotFound,
                "accountId",
            ));
        };
        let mut candidate = journal.clone();
        let result = candidate.settle(command)?;
        self.journals.insert(account_id.to_owned(), candidate);
        Ok(result)
    }

    /// 更新账户活动条目的累计已释放容量；失败时不替换 registry 中的原 journal。
    pub fn release_held_capacity(
        &mut self,
        account_id: &str,
        reservation_id: &str,
        cumulative_released: Money,
    ) -> Result<MarginCapacityEntryV1, MarginCapacityJournalError> {
        let Some(journal) = self.journals.get(account_id) else {
            return Err(error(
                MarginCapacityJournalErrorCode::EntryNotFound,
                "accountId",
            ));
        };
        let mut candidate = journal.clone();
        let entry = candidate.release_held_capacity(reservation_id, cumulative_released)?;
        self.journals.insert(account_id.to_owned(), candidate);
        Ok(entry)
    }

    /// 按账户 ID 顺序返回全部 journal 快照。
    #[must_use]
    pub fn snapshots(&self) -> Vec<MarginCapacitySnapshotV1> {
        self.journals
            .values()
            .map(MarginCapacityJournalV1::snapshot)
            .collect()
    }

    /// 返回指定账户的活动条目。
    #[must_use]
    pub fn held_entries(&self, account_id: &str) -> Vec<&MarginCapacityEntryV1> {
        self.journal(account_id).map_or_else(Vec::new, |journal| {
            journal
                .entries()
                .iter()
                .filter(|entry| entry.is_held())
                .collect()
        })
    }

    /// 按公司目录股票主键映射重建全部账户 journal，并保持账户与策略绑定。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &std::collections::BTreeMap<String, String>,
    ) -> Result<Self, MarginCapacityJournalError> {
        let mut journals = BTreeMap::new();
        for (account_id, journal) in &self.journals {
            let mapped = journal.rekey_company_catalog(instrument_ids)?;
            if journals.insert(account_id.clone(), mapped).is_some() {
                return Err(error(
                    MarginCapacityJournalErrorCode::DuplicateAccount,
                    "rekey.journals",
                ));
            }
        }
        Ok(Self {
            generation_id: self.generation_id,
            policy: self.policy.clone(),
            journals,
        })
    }
}

const fn error(
    code: MarginCapacityJournalErrorCode,
    field: &'static str,
) -> MarginCapacityJournalError {
    MarginCapacityJournalError::new(code, field)
}
