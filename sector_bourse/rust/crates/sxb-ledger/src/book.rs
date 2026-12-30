//! 确定性内存账本的提交、精确重放、账户投影、分区哈希和快照恢复。
//!
//! 提交顺序固定为：校验状态、交易身份、幂等身份和单调 tick，构造私有候选投影，拒绝负现金，
//! 最后一次性发布全部 BTree 索引。失败候选不得留下部分索引或投影；全局交易和幂等身份跨账户
//! 唯一。
//!
//! 本模块不实现跨 owner 暂存发布、回调回滚或 StateStore 物理载荷。`InMemoryLedger` 不内建同步，
//! 调用方必须提供单写者边界；生产解码还需在入口执行显式集合和长度上限。
//!
//! 最近修改：2026-12-30

use crate::contracts::{AccountCode, LedgerError, LedgerErrorCode, LedgerStatus};
use crate::digest::transaction_order;
use crate::model::{LedgerPosting, LedgerTransaction};
use crate::snapshot::{compute_hash_from_iter, LedgerSnapshot};
use std::cmp::Ordering;
use std::collections::BTreeMap;
use sxb_types::Money;

/// 一次成功追加或精确重放的提交结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CommitResult {
    /// 交易刚刚提交成功。
    Committed,
    /// 相同交易身份和载荷此前已经存在。
    Replayed,
}

/// 一个账户代码的不可变借方与贷方合计。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct AccountBalance {
    account_code: AccountCode,
    debit: Money,
    credit: Money,
}

impl AccountBalance {
    fn zero(account_code: AccountCode) -> Self {
        Self {
            account_code,
            debit: Money::zero(),
            credit: Money::zero(),
        }
    }

    fn add_posting(&mut self, posting: &LedgerPosting) -> Result<(), LedgerError> {
        self.debit = self
            .debit
            .checked_add(posting.debit_amount())
            .map_err(|_| overflow())?;
        self.credit = self
            .credit
            .checked_add(posting.credit_amount())
            .map_err(|_| overflow())?;
        Ok(())
    }

    /// 返回表示账户。
    #[must_use]
    pub const fn account_code(self) -> AccountCode {
        self.account_code
    }

    /// 返回非负借方总计。
    #[must_use]
    pub const fn debit(self) -> Money {
        self.debit
    }

    /// 返回非负信用点总计。
    #[must_use]
    pub const fn credit(self) -> Money {
        self.credit
    }

    /// 返回借方减去信用点。
    pub fn net_debit(self) -> Result<Money, LedgerError> {
        self.debit.checked_sub(self.credit).map_err(|_| overflow())
    }
}

/// 不可变账户-分区投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AccountProjection {
    balances: BTreeMap<AccountCode, AccountBalance>,
}

impl AccountProjection {
    /// 创建空投影带有零 lookup 值用于每个账户。
    #[must_use]
    pub fn empty() -> Self {
        let balances = AccountCode::ALL
            .into_iter()
            .map(|account| (account, AccountBalance::zero(account)))
            .collect();
        Self { balances }
    }

    /// 返回一个账户 balance。
    #[must_use]
    pub fn balance_of(&self, account_code: AccountCode) -> AccountBalance {
        self.balances
            .get(&account_code)
            .copied()
            .unwrap_or_else(|| AccountBalance::zero(account_code))
    }

    /// 返回有符号借方-减去-信用点总计的 five 现金 subaccounts。
    pub fn cash_subaccount_total(&self) -> Result<Money, LedgerError> {
        let mut total = Money::zero();
        for account in AccountCode::ALL {
            if account.is_cash_subaccount() {
                total = total
                    .checked_add(self.balance_of(account).net_debit()?)
                    .map_err(|_| overflow())?;
            }
        }
        Ok(total)
    }

    /// 返回第一负现金 subaccount 在稳定枚举订单。
    pub fn first_negative_cash_subaccount(&self) -> Result<Option<AccountCode>, LedgerError> {
        for account in AccountCode::ALL {
            if account.is_cash_subaccount() && self.balance_of(account).net_debit()?.is_negative() {
                return Ok(Some(account));
            }
        }
        Ok(None)
    }

    fn add_transaction(&mut self, transaction: &LedgerTransaction) -> Result<(), LedgerError> {
        for posting in transaction.postings() {
            let balance = self
                .balances
                .entry(posting.account_code())
                .or_insert_with(|| AccountBalance::zero(posting.account_code()));
            balance.add_posting(posting)?;
        }
        Ok(())
    }
}

/// 确定性仅追加内存中账本。
#[derive(Clone, Debug, Default)]
pub struct InMemoryLedger {
    by_transaction_id: BTreeMap<String, LedgerTransaction>,
    by_idempotency_key: BTreeMap<String, LedgerTransaction>,
    by_account_id: BTreeMap<String, BTreeMap<AccountTransactionOrder, LedgerTransaction>>,
    projections: BTreeMap<String, AccountProjection>,
    last_tick_by_account: BTreeMap<String, u64>,
    revision: u64,
    // 规范账本哈希覆盖完整历史；仅在交易真正提交时重算，市场跨日等只读路径直接复用。
    state_hash: Option<String>,
}

/// 账户内规范交易顺序；读取最近流水时无需复制和重排全部历史。
#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
struct AccountTransactionOrder {
    tick: u64,
    transaction_id: String,
}

impl AccountTransactionOrder {
    fn from_transaction(transaction: &LedgerTransaction) -> Self {
        Self {
            tick: transaction.tick(),
            transaction_id: transaction.transaction_id().to_owned(),
        }
    }
}

impl InMemoryLedger {
    /// 创建一个空账本。
    #[must_use]
    pub fn new() -> Self {
        Self::default()
    }

    /// 返回进程内 revision；每笔新提交交易都会推进该值。
    #[must_use]
    pub(crate) const fn revision(&self) -> u64 {
        self.revision
    }

    /// 返回已提交交易数量用于一个账户分区。
    #[must_use]
    pub(crate) fn account_transaction_count(&self, account_id: &str) -> u64 {
        self.by_account_id
            .get(account_id)
            .map_or(0, |transactions| transactions.len() as u64)
    }

    /// 返回已提交交易由 全局交易身份。
    #[must_use]
    pub(crate) fn transaction_by_id(&self, transaction_id: &str) -> Option<&LedgerTransaction> {
        self.by_transaction_id.get(transaction_id)
    }

    /// 返回已提交交易由 全局幂等身份。
    #[must_use]
    pub(crate) fn transaction_by_idempotency_key(
        &self,
        idempotency_key: &str,
    ) -> Option<&LedgerTransaction> {
        self.by_idempotency_key.get(idempotency_key)
    }

    /// 返回精确已提交交易 scoped 到一个所属账户。
    #[must_use]
    pub fn find_committed_transaction(
        &self,
        account_id: &str,
        transaction_id: &str,
    ) -> Option<&LedgerTransaction> {
        self.by_transaction_id
            .get(transaction_id)
            .filter(|transaction| transaction.account_id() == account_id)
    }

    /// 返回一个账户最近的已提交交易，按规范时间顺序从新到旧排列。
    ///
    /// 该读取只遍历账户有序键中请求的数量，不捕获快照、不计算哈希，也不暴露暂存候选。
    #[must_use]
    pub fn recent_committed_transactions(
        &self,
        account_id: &str,
        limit: usize,
    ) -> Vec<&LedgerTransaction> {
        if limit == 0 {
            return Vec::new();
        }
        self.by_account_id
            .get(account_id)
            .map(|transactions| transactions.values().rev().take(limit).collect())
            .unwrap_or_default()
    }

    /// 捕获全部已提交账户带有规范交易 ordering。
    pub fn capture_snapshot(&self) -> Result<LedgerSnapshot, LedgerError> {
        let mut accounts = BTreeMap::new();
        for (account_id, transactions) in &self.by_account_id {
            // 内层 BTreeMap 已按 (tick, transactionId) 规范排序，直接复制即可保持快照顺序。
            accounts.insert(
                account_id.clone(),
                transactions.values().cloned().collect::<Vec<_>>(),
            );
        }
        LedgerSnapshot::new(accounts)
    }

    /// 返回当前账本规范状态哈希；账本未变化时复用已校验缓存。
    pub fn state_hash(&self) -> Result<String, LedgerError> {
        if let Some(cached) = self.state_hash.as_ref() {
            return Ok(cached.clone());
        }
        self.compute_state_hash()
    }

    fn compute_state_hash(&self) -> Result<String, LedgerError> {
        compute_hash_from_iter(
            self.by_account_id.len(),
            self.by_account_id
                .iter()
                .map(|(account_id, transactions)| (account_id, transactions.values())),
        )
    }

    /// 恢复一个完整快照到 fresh 账本不包含 restoring 暂存状态。
    pub fn restore_snapshot(snapshot: &LedgerSnapshot) -> Result<Self, LedgerError> {
        let mut restored = Self::new();
        for (account_id, transactions) in snapshot.transactions_by_account() {
            if transactions.is_empty() {
                return Err(LedgerError::new(
                    LedgerErrorCode::InvalidPosting,
                    Some("ledger snapshot contains an empty account partition".to_owned()),
                ));
            }
            let mut account_transactions = BTreeMap::new();
            let mut projection = AccountProjection::empty();
            let mut previous: Option<&LedgerTransaction> = None;
            let mut last_tick = None;
            for transaction in transactions {
                if transaction.account_id() != account_id {
                    return Err(LedgerError::new(
                        LedgerErrorCode::InvalidPosting,
                        Some("ledger snapshot account mismatch".to_owned()),
                    ));
                }
                if previous
                    .is_some_and(|value| transaction_order(value, transaction) != Ordering::Less)
                {
                    return Err(LedgerError::new(
                        LedgerErrorCode::InvalidPosting,
                        Some("ledger snapshot transaction order is invalid".to_owned()),
                    ));
                }
                if transaction.status() != LedgerStatus::Committed {
                    return Err(LedgerError::new(
                        LedgerErrorCode::InvalidTransactionStatus,
                        Some("ledger snapshot contains a non-committed transaction".to_owned()),
                    ));
                }
                if restored
                    .by_transaction_id
                    .contains_key(transaction.transaction_id())
                {
                    return Err(LedgerError::new(
                        LedgerErrorCode::TransactionIdConflict,
                        Some(
                            "ledger snapshot contains a duplicate transaction identity".to_owned(),
                        ),
                    ));
                }
                if restored
                    .by_idempotency_key
                    .contains_key(transaction.idempotency_key())
                {
                    return Err(LedgerError::new(
                        LedgerErrorCode::IdempotencyKeyConflict,
                        Some("ledger snapshot contains a duplicate idempotency key".to_owned()),
                    ));
                }

                projection.add_transaction(transaction)?;
                account_transactions.insert(
                    AccountTransactionOrder::from_transaction(transaction),
                    transaction.clone(),
                );
                restored
                    .by_transaction_id
                    .insert(transaction.transaction_id().to_owned(), transaction.clone());
                restored.by_idempotency_key.insert(
                    transaction.idempotency_key().to_owned(),
                    transaction.clone(),
                );
                last_tick = Some(transaction.tick());
                previous = Some(transaction);
            }
            if projection.first_negative_cash_subaccount()?.is_some()
                || projection.cash_subaccount_total()?.is_negative()
            {
                return Err(LedgerError::new(
                    LedgerErrorCode::NegativeCashSubaccount,
                    Some("ledger snapshot final cash projection is negative".to_owned()),
                ));
            }
            restored
                .by_account_id
                .insert(account_id.clone(), account_transactions);
            restored.projections.insert(account_id.clone(), projection);
            let last_tick = last_tick.ok_or_else(|| {
                LedgerError::new(
                    LedgerErrorCode::InvalidPosting,
                    Some("ledger snapshot account partition has no committed tick".to_owned()),
                )
            })?;
            restored
                .last_tick_by_account
                .insert(account_id.clone(), last_tick);
        }
        if restored.capture_snapshot()? != *snapshot {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidPosting,
                Some("restored ledger snapshot does not match".to_owned()),
            ));
        }
        restored.state_hash = Some(snapshot.state_hash().to_owned());
        Ok(restored)
    }

    /// 校验并原子追加一笔已提交交易。
    pub fn commit(&mut self, transaction: LedgerTransaction) -> Result<CommitResult, LedgerError> {
        if transaction.status() != LedgerStatus::Committed {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidTransactionStatus,
                Some("only COMMITTED transactions may enter the ledger".to_owned()),
            ));
        }
        if let Some(existing) = self.by_transaction_id.get(transaction.transaction_id()) {
            return if existing == &transaction {
                Ok(CommitResult::Replayed)
            } else {
                Err(LedgerError::new(
                    LedgerErrorCode::TransactionIdConflict,
                    Some("transaction id already has a different payload".to_owned()),
                ))
            };
        }
        if self
            .by_idempotency_key
            .contains_key(transaction.idempotency_key())
        {
            return Err(LedgerError::new(
                LedgerErrorCode::IdempotencyKeyConflict,
                Some("idempotency key already has a different transaction".to_owned()),
            ));
        }
        if self
            .last_tick_by_account
            .get(transaction.account_id())
            .is_some_and(|last| transaction.tick() < *last)
        {
            return Err(LedgerError::new(
                LedgerErrorCode::NonMonotonicTick,
                Some("transaction tick precedes the account's latest tick".to_owned()),
            ));
        }

        let mut projection = self
            .projections
            .get(transaction.account_id())
            .cloned()
            .unwrap_or_else(AccountProjection::empty);
        projection.add_transaction(&transaction)?;
        if projection.first_negative_cash_subaccount()?.is_some()
            || projection.cash_subaccount_total()?.is_negative()
        {
            return Err(LedgerError::new(
                LedgerErrorCode::NegativeCashSubaccount,
                Some("commit would make a cash subaccount negative".to_owned()),
            ));
        }

        let next_revision = self.revision.checked_add(1).ok_or_else(overflow)?;
        let transaction_id = transaction.transaction_id().to_owned();
        let idempotency_key = transaction.idempotency_key().to_owned();
        let account_id = transaction.account_id().to_owned();
        let account_order = AccountTransactionOrder::from_transaction(&transaction);
        let previous_projection = self.projections.get(&account_id).cloned();
        let previous_tick = self.last_tick_by_account.get(&account_id).copied();
        let previous_revision = self.revision;
        self.by_transaction_id
            .insert(transaction_id.clone(), transaction.clone());
        self.by_idempotency_key
            .insert(idempotency_key.clone(), transaction.clone());
        self.by_account_id
            .entry(account_id.clone())
            .or_default()
            .insert(account_order.clone(), transaction.clone());
        self.last_tick_by_account
            .entry(account_id.clone())
            .and_modify(|last| *last = (*last).max(transaction.tick()))
            .or_insert(transaction.tick());
        self.projections.insert(account_id.clone(), projection);
        self.revision = next_revision;
        match self.compute_state_hash() {
            Ok(state_hash) => {
                self.state_hash = Some(state_hash);
                Ok(CommitResult::Committed)
            }
            Err(error) => {
                // 哈希生成在发布后失败时完整撤销本次追加，保持索引、投影和缓存一致。
                self.by_transaction_id.remove(&transaction_id);
                self.by_idempotency_key.remove(&idempotency_key);
                let remove_account =
                    self.by_account_id
                        .get_mut(&account_id)
                        .is_some_and(|transactions| {
                            transactions.remove(&account_order);
                            transactions.is_empty()
                        });
                if remove_account {
                    self.by_account_id.remove(&account_id);
                }
                match previous_projection {
                    Some(projection) => {
                        self.projections.insert(account_id.clone(), projection);
                    }
                    None => {
                        self.projections.remove(&account_id);
                    }
                }
                match previous_tick {
                    Some(tick) => {
                        self.last_tick_by_account.insert(account_id, tick);
                    }
                    None => {
                        self.last_tick_by_account.remove(&account_id);
                    }
                }
                self.revision = previous_revision;
                Err(error)
            }
        }
    }

    /// 返回账户投影。
    #[must_use]
    pub fn account_projection(&self, account_id: &str) -> AccountProjection {
        self.projections
            .get(account_id)
            .cloned()
            .unwrap_or_else(AccountProjection::empty)
    }

    /// 返回确定性规范 SHA-256 账本分区哈希。
    #[must_use]
    pub fn ledger_hash(&self, account_id: &str) -> String {
        let mut transactions = self
            .by_account_id
            .get(account_id)
            .map(|values| values.values().collect())
            .unwrap_or_default();
        crate::digest::ledger_hash(account_id, &mut transactions)
    }
}

fn overflow() -> LedgerError {
    LedgerError::new(LedgerErrorCode::AccountingOverflow, None)
}

#[cfg(test)]
mod tests {
    use super::{CommitResult, InMemoryLedger};
    use crate::{
        AccountCode, LedgerErrorCode, LedgerSnapshot, LedgerStatus, LedgerTransactionKind,
    };
    use crate::{LedgerPosting, LedgerTransaction};
    use std::io;
    use sxb_types::Money;

    fn opening(
        tick: u64,
        amount: i64,
        id: &str,
        key: &str,
    ) -> Result<LedgerTransaction, crate::LedgerError> {
        opening_for("account-player", tick, amount, id, key)
    }

    fn opening_for(
        account_id: &str,
        tick: u64,
        amount: i64,
        id: &str,
        key: &str,
    ) -> Result<LedgerTransaction, crate::LedgerError> {
        let debit =
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(amount));
        let credit = LedgerPosting::credit_posting(
            AccountCode::ExternalFleet,
            Money::from_minor_units(amount),
        );
        let postings = debit.and_then(|debit| credit.map(|credit| vec![credit, debit]))?;
        LedgerTransaction::new(
            id.to_owned(),
            account_id.to_owned(),
            key.to_owned(),
            tick,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            postings,
        )
    }

    #[test]
    fn commit_updates_projection_and_exact_replay_is_idempotent(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut ledger = InMemoryLedger::new();
        let transaction = opening(0, 100_000, "tx-1", "key-1")?;
        assert_eq!(
            ledger.commit(transaction.clone()),
            Ok(CommitResult::Committed)
        );
        assert_eq!(ledger.commit(transaction), Ok(CommitResult::Replayed));
        let projection = ledger.account_projection("account-player");
        assert_eq!(
            projection.balance_of(AccountCode::CashFree).net_debit(),
            Ok(Money::from_minor_units(100_000))
        );
        Ok(())
    }

    #[test]
    fn recent_committed_transactions_are_account_scoped_and_canonically_ordered(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut ledger = InMemoryLedger::new();
        ledger.commit(opening(1, 1, "tx-z", "key-z")?)?;
        ledger.commit(opening(1, 1, "tx-a", "key-a")?)?;
        ledger.commit(opening(2, 1, "tx-new", "key-new")?)?;
        ledger.commit(opening_for("account-other", 3, 1, "tx-other", "key-other")?)?;

        let recent = ledger.recent_committed_transactions("account-player", 2);
        assert_eq!(
            recent
                .iter()
                .map(|transaction| transaction.transaction_id())
                .collect::<Vec<_>>(),
            vec!["tx-new", "tx-z"]
        );
        assert!(ledger
            .recent_committed_transactions("account-player", 0)
            .is_empty());
        assert_eq!(
            ledger
                .find_committed_transaction("account-player", "tx-a")
                .map(LedgerTransaction::transaction_id),
            Some("tx-a")
        );
        Ok(())
    }

    #[test]
    fn identity_and_tick_conflicts_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
        let mut ledger = InMemoryLedger::new();
        let first = opening(2, 100_000, "tx-1", "key-1")?;
        assert!(ledger.commit(first).is_ok());
        let same_id = opening(3, 100_000, "tx-1", "key-2")?;
        assert!(matches!(
            ledger.commit(same_id),
            Err(error) if error.code() == LedgerErrorCode::TransactionIdConflict
        ));
        let old_tick = opening(1, 100_000, "tx-2", "key-3")?;
        assert!(matches!(
            ledger.commit(old_tick),
            Err(error) if error.code() == LedgerErrorCode::NonMonotonicTick
        ));
        Ok(())
    }

    #[test]
    fn negative_cash_subaccount_rejects_without_publication(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut ledger = InMemoryLedger::new();
        let withdraw = opening(0, 1, "tx-1", "key-1")?;
        assert!(ledger.commit(withdraw).is_ok());
        let baseline = ledger.account_projection("account-player");
        let debit =
            LedgerPosting::credit_posting(AccountCode::CashFree, Money::from_minor_units(2));
        let credit =
            LedgerPosting::debit_posting(AccountCode::ExternalFleet, Money::from_minor_units(2));
        let postings = debit.and_then(|debit| credit.map(|credit| vec![credit, debit]));
        let postings = postings?;
        let failed = LedgerTransaction::new(
            "tx-2".to_owned(),
            "account-player".to_owned(),
            "key-2".to_owned(),
            1,
            LedgerTransactionKind::Withdrawal,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            postings,
        );
        let failed = failed?;
        assert!(matches!(
            ledger.commit(failed),
            Err(error) if error.code() == LedgerErrorCode::NegativeCashSubaccount
        ));
        assert_eq!(ledger.account_projection("account-player"), baseline);
        Ok(())
    }

    #[test]
    fn shared_java_rust_opening_fixture_matches() -> Result<(), Box<dyn std::error::Error>> {
        let fixture = include_str!("../../../fixtures/ledger/opening-balance-v1.properties");
        fn value<'a>(fixture: &'a str, key: &str) -> Result<&'a str, io::Error> {
            fixture
                .lines()
                .find_map(|line| line.strip_prefix(&format!("{key}=")))
                .ok_or_else(|| {
                    io::Error::new(
                        io::ErrorKind::InvalidData,
                        format!("missing fixture key {key}"),
                    )
                })
        }

        let debit = LedgerPosting::debit_posting(
            AccountCode::CashFree,
            Money::from_minor_units(value(fixture, "cashDebitMinor")?.parse()?),
        );
        let credit = LedgerPosting::credit_posting(
            AccountCode::ExternalFleet,
            Money::from_minor_units(value(fixture, "externalCreditMinor")?.parse()?),
        );
        let postings = debit.and_then(|debit| credit.map(|credit| vec![credit, debit]));
        let postings = postings?;
        let transaction = LedgerTransaction::new(
            value(fixture, "transactionId")?.to_owned(),
            value(fixture, "accountId")?.to_owned(),
            value(fixture, "idempotencyKey")?.to_owned(),
            value(fixture, "tick")?.parse()?,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            postings,
        );
        let transaction = transaction?;
        let mut ledger = InMemoryLedger::new();
        ledger.commit(transaction)?;
        let snapshot = ledger.capture_snapshot()?;
        assert_eq!(ledger.state_hash()?, snapshot.state_hash());
        let account_id = value(fixture, "accountId")?;
        let projection = ledger.account_projection(account_id);
        assert_eq!(
            projection.balance_of(AccountCode::CashFree).debit(),
            Money::from_minor_units(value(fixture, "expectedCashFreeDebitMinor")?.parse()?)
        );
        assert_eq!(
            projection.balance_of(AccountCode::ExternalFleet).credit(),
            Money::from_minor_units(value(fixture, "expectedExternalCreditMinor")?.parse()?)
        );
        assert_eq!(
            ledger.ledger_hash(account_id),
            value(fixture, "expectedLedgerHash")?
        );
        assert_eq!(
            snapshot.state_hash(),
            value(fixture, "expectedSnapshotHash")?
        );
        Ok(())
    }

    #[test]
    fn snapshot_restore_rebuilds_multiple_accounts_and_accepts_future_commit(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut source = InMemoryLedger::new();
        source.commit(opening_for("account-a", 1, 10, "tx-a-1", "key-a-1")?)?;
        source.commit(opening_for("account-b", 1, 20, "tx-b-1", "key-b-1")?)?;
        let snapshot = source.capture_snapshot()?;

        let mut restored = InMemoryLedger::restore_snapshot(&snapshot)?;
        assert_eq!(restored.capture_snapshot()?, snapshot);
        assert_eq!(restored.state_hash()?, snapshot.state_hash());
        restored.commit(opening_for("account-b", 2, 5, "tx-b-2", "key-b-2")?)?;
        assert_eq!(
            restored.state_hash()?,
            restored.capture_snapshot()?.state_hash()
        );
        assert_eq!(
            restored
                .account_projection("account-b")
                .balance_of(AccountCode::CashFree)
                .net_debit()?,
            Money::from_minor_units(25)
        );
        Ok(())
    }

    #[test]
    fn snapshot_restore_rejects_empty_account_partition() -> Result<(), Box<dyn std::error::Error>>
    {
        let mut accounts = std::collections::BTreeMap::new();
        accounts.insert("account-empty".to_owned(), Vec::new());
        let empty = LedgerSnapshot::new(accounts)?;
        assert!(matches!(
            InMemoryLedger::restore_snapshot(&empty),
            Err(error) if error.code() == LedgerErrorCode::InvalidPosting
        ));
        Ok(())
    }

    #[test]
    fn snapshot_restore_rejects_duplicate_global_idempotency_key(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut accounts = std::collections::BTreeMap::new();
        accounts.insert(
            "account-a".to_owned(),
            vec![opening_for("account-a", 1, 10, "tx-a", "shared-key")?],
        );
        accounts.insert(
            "account-b".to_owned(),
            vec![opening_for("account-b", 1, 10, "tx-b", "shared-key")?],
        );
        let duplicate = LedgerSnapshot::new(accounts)?;
        assert!(matches!(
            InMemoryLedger::restore_snapshot(&duplicate),
            Err(error) if error.code() == LedgerErrorCode::IdempotencyKeyConflict
        ));
        Ok(())
    }

    #[test]
    fn snapshot_restore_rejects_noncanonical_transaction_order(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut ledger = InMemoryLedger::new();
        ledger.commit(opening(1, 10, "tx-1", "key-1")?)?;
        ledger.commit(opening(2, 10, "tx-2", "key-2")?)?;
        let mut accounts = ledger.capture_snapshot()?.transactions_by_account().clone();
        let transactions = accounts.get_mut("account-player").ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "missing account")
        })?;
        transactions.reverse();
        let reversed = LedgerSnapshot::new(accounts)?;
        assert!(matches!(
            InMemoryLedger::restore_snapshot(&reversed),
            Err(error) if error.code() == LedgerErrorCode::InvalidPosting
        ));
        Ok(())
    }
}
