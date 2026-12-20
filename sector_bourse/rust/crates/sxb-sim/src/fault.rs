//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/fault.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   按仿真步和检查点一次性注入故障，并按显式批次上限实现重复与乱序回调交付。
//!
//! 边界与不变量：
//!   故障计划不设置业务容量上限，同一步同一检查点只能登记一次；`max_batch` 只分段交付，
//!   未交付回调继续留队。乱序采用确定的批次反转，重复只复制该批第一条，不读取系统随机或时间。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::SimError;
use crate::event::EventQueue;

/// 可注入故障的确定性检查点。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub enum FaultPoint {
    /// 状态机转换和 oracle 校验之前。
    BeforeCommit,
    /// 状态机转换已在易失候选上完成、日志尚未持久化。
    AfterCommit,
    /// 持久化日志写入之前。
    BeforePersistence,
    /// 持久化日志写入完成之后。
    AfterPersistence,
    /// 下一次回调批次向第一条回调插入一次重复交付。
    CallbackDuplicate,
    /// 下一次回调批次按确定的逆序交付。
    CallbackOutOfOrder,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct FaultDirective {
    step: u64,
    point: FaultPoint,
}

/// 不设业务容量上限的故障注入计划。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct FaultPlan {
    directives: Vec<FaultDirective>,
}

impl FaultPlan {
    /// 创建空故障计划。
    #[must_use]
    pub const fn new() -> Self {
        Self {
            directives: Vec::new(),
        }
    }

    /// 返回已登记的故障数。
    #[must_use]
    pub fn len(&self) -> usize {
        self.directives.len()
    }

    /// 判断计划是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.directives.is_empty()
    }

    /// 为指定仿真步和检查点登记一次性故障。
    pub fn schedule(&mut self, step: u64, point: FaultPoint) -> Result<(), SimError> {
        if self
            .directives
            .iter()
            .any(|directive| directive.step == step && directive.point == point)
        {
            return Err(SimError::DuplicateFaultDirective { step, point });
        }
        self.directives.push(FaultDirective { step, point });
        Ok(())
    }

    /// 把计划转换成可消费的一次性故障注入器。
    #[must_use]
    pub fn into_injector(self) -> FaultInjector {
        FaultInjector {
            directives: self
                .directives
                .into_iter()
                .map(|directive| FaultState {
                    step: directive.step,
                    point: directive.point,
                    fired: false,
                })
                .collect(),
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct FaultState {
    step: u64,
    point: FaultPoint,
    fired: bool,
}

/// 消费一次性故障指令的注入器。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FaultInjector {
    directives: Vec<FaultState>,
}

impl FaultInjector {
    /// 返回尚未触发的故障数。
    #[must_use]
    pub fn remaining(&self) -> usize {
        self.directives
            .iter()
            .filter(|directive| !directive.fired)
            .count()
    }

    pub(crate) fn would_trigger(&self, step: u64, point: FaultPoint) -> bool {
        self.directives
            .iter()
            .any(|directive| !directive.fired && directive.step == step && directive.point == point)
    }

    /// 检查并消费指定步和检查点的故障；每个登记项只触发一次。
    pub fn check(&mut self, step: u64, point: FaultPoint) -> bool {
        for directive in &mut self.directives {
            if !directive.fired && directive.step == step && directive.point == point {
                directive.fired = true;
                return true;
            }
        }
        false
    }
}

/// 回调调度器保存的不可变事件载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ScheduledCallback<T> {
    callback_id: u64,
    payload: T,
}

impl<T> ScheduledCallback<T> {
    /// 返回稳定回调身份。
    #[must_use]
    pub const fn callback_id(&self) -> u64 {
        self.callback_id
    }

    /// 返回回调载荷引用。
    #[must_use]
    pub const fn payload(&self) -> &T {
        &self.payload
    }
}

/// 单次回调交付及重复/乱序标记。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DeliveredCallback<T> {
    /// 回调身份。
    pub callback_id: u64,
    /// 本调度器内严格递增的交付序号。
    pub ordinal: u64,
    /// 回调载荷。
    pub payload: T,
    /// 本项是否为故障注入产生的重复交付。
    pub duplicate: bool,
    /// 本项是否处于逆序故障批次。
    pub reordered: bool,
}

/// 使用确定性事件队列并按批次交付回调的调度器。
#[derive(Clone, Debug)]
pub struct CallbackDispatcher<T> {
    queue: EventQueue<ScheduledCallback<T>>,
    max_batch: usize,
    next_ordinal: Option<u64>,
}

impl<T: Clone> CallbackDispatcher<T> {
    /// 创建只限制单批交付数量、不限制待处理总数的调度器。
    pub fn new(max_batch: usize) -> Result<Self, SimError> {
        if max_batch == 0 {
            return Err(SimError::InvalidConfiguration(
                "callback batch limit must be nonzero",
            ));
        }
        Ok(Self {
            queue: EventQueue::new(),
            max_batch,
            next_ordinal: Some(1),
        })
    }

    /// 在指定到期 tick 调度一个回调。
    pub fn schedule(&mut self, due_at: u64, callback_id: u64, payload: T) -> Result<(), SimError> {
        self.queue
            .schedule(
                due_at,
                ScheduledCallback {
                    callback_id,
                    payload,
                },
            )
            .map(|_| ())
    }

    /// 返回到期队列当前长度。
    #[must_use]
    pub fn pending_len(&self) -> usize {
        self.queue.len()
    }

    /// 交付指定逻辑时间之前至多 `max_batch` 条到期回调。
    ///
    /// 乱序检查点反转本批顺序；重复检查点在本批第一条后立即复制一条。
    /// 单批输出最多为 `max_batch + 1`，避免无界扩张。
    pub fn deliver_due(
        &mut self,
        now: u64,
        faults: &mut FaultInjector,
        step: u64,
    ) -> Result<Vec<DeliveredCallback<T>>, SimError> {
        let available_due = self.queue.due_count(now).min(self.max_batch);
        if available_due == 0 {
            return Ok(Vec::new());
        }

        let duplicate_requested = faults.would_trigger(step, FaultPoint::CallbackDuplicate);
        let required_outputs = available_due
            .checked_add(usize::from(duplicate_requested))
            .ok_or(SimError::ArithmeticOverflow("callback batch"))?;
        let first_ordinal = self
            .next_ordinal
            .ok_or(SimError::SequenceExhausted("callback"))?;
        let last_offset = required_outputs
            .checked_sub(1)
            .ok_or(SimError::InvalidConfiguration(
                "callback batch must be nonzero",
            ))?;
        let last_offset_u64 = u64::try_from(last_offset)
            .map_err(|_| SimError::ArithmeticOverflow("callback ordinal range"))?;
        let last_ordinal = first_ordinal
            .checked_add(last_offset_u64)
            .ok_or(SimError::SequenceExhausted("callback"))?;
        let next_ordinal = last_ordinal.checked_add(1);
        let mut ordinals = Vec::with_capacity(required_outputs);
        for offset in 0..required_outputs {
            let offset_u64 = u64::try_from(offset)
                .map_err(|_| SimError::ArithmeticOverflow("callback ordinal"))?;
            let ordinal = first_ordinal
                .checked_add(offset_u64)
                .ok_or(SimError::SequenceExhausted("callback"))?;
            ordinals.push(ordinal);
        }

        let reordered = faults.check(step, FaultPoint::CallbackOutOfOrder);
        let duplicate = faults.check(step, FaultPoint::CallbackDuplicate);
        let mut due = self.queue.drain_due_at(now, available_due);
        if reordered {
            due.reverse();
        }
        let mut delivered = Vec::with_capacity(required_outputs);
        let mut ordinal_iter = ordinals.into_iter();
        for (index, (_, callback)) in due.into_iter().enumerate() {
            let ordinal = ordinal_iter
                .next()
                .ok_or(SimError::SequenceExhausted("callback"))?;
            delivered.push(DeliveredCallback {
                callback_id: callback.callback_id,
                ordinal,
                payload: callback.payload.clone(),
                duplicate: false,
                reordered,
            });
            if duplicate && index == 0 {
                let duplicate_ordinal = ordinal_iter
                    .next()
                    .ok_or(SimError::SequenceExhausted("callback"))?;
                delivered.push(DeliveredCallback {
                    callback_id: callback.callback_id,
                    ordinal: duplicate_ordinal,
                    payload: callback.payload,
                    duplicate: true,
                    reordered,
                });
            }
        }
        self.next_ordinal = next_ordinal;
        Ok(delivered)
    }
}

#[cfg(test)]
mod tests {
    use super::{CallbackDispatcher, FaultInjector, FaultPlan, FaultPoint};
    use crate::error::SimError;

    #[test]
    fn fault_directive_fires_once_and_duplicate_schedule_is_rejected() -> Result<(), SimError> {
        let mut plan = FaultPlan::new();
        assert_eq!(plan.schedule(3, FaultPoint::AfterCommit), Ok(()));
        assert!(matches!(
            plan.schedule(3, FaultPoint::AfterCommit),
            Err(SimError::DuplicateFaultDirective { .. })
        ));
        let mut injector = plan.into_injector();
        assert!(injector.check(3, FaultPoint::AfterCommit));
        assert!(!injector.check(3, FaultPoint::AfterCommit));
        assert_eq!(injector.remaining(), 0);
        Ok(())
    }

    #[test]
    fn fault_plan_grows_without_an_internal_capacity_limit() -> Result<(), SimError> {
        let mut plan = FaultPlan::new();
        for step in 0_u64..1024 {
            plan.schedule(step, FaultPoint::BeforeCommit)?;
        }
        assert_eq!(plan.len(), 1024);
        let mut injector = plan.into_injector();
        for step in 0_u64..1024 {
            assert!(injector.check(step, FaultPoint::BeforeCommit));
        }
        assert_eq!(injector.remaining(), 0);
        Ok(())
    }

    #[test]
    fn duplicate_and_out_of_order_callbacks_are_deterministic(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let run = |duplicate: bool, reorder: bool| -> Result<Vec<(u64, bool, bool)>, SimError> {
            let mut dispatcher = CallbackDispatcher::new(8)?;
            dispatcher.schedule(5, 10, "a")?;
            dispatcher.schedule(5, 11, "b")?;
            dispatcher.schedule(5, 12, "c")?;
            let mut plan = FaultPlan::new();
            if reorder {
                plan.schedule(1, FaultPoint::CallbackOutOfOrder)?;
            }
            if duplicate {
                plan.schedule(1, FaultPoint::CallbackDuplicate)?;
            }
            let mut injector: FaultInjector = plan.into_injector();
            let delivered = dispatcher.deliver_due(5, &mut injector, 1)?;
            Ok(delivered
                .into_iter()
                .map(|item| (item.callback_id, item.duplicate, item.reordered))
                .collect())
        };

        assert_eq!(run(true, true)?, run(true, true)?);
        assert_eq!(
            run(false, false)?,
            vec![(10, false, false), (11, false, false), (12, false, false)]
        );
        assert_eq!(
            run(false, true)?,
            vec![(12, false, true), (11, false, true), (10, false, true)]
        );
        assert_eq!(
            run(true, false)?,
            vec![
                (10, false, false),
                (10, true, false),
                (11, false, false),
                (12, false, false)
            ]
        );
        Ok(())
    }

    #[test]
    fn callback_ordinal_exhaustion_is_atomic() -> Result<(), SimError> {
        let mut dispatcher = CallbackDispatcher::new(2)?;
        dispatcher.schedule(5, 10, "a")?;
        dispatcher.schedule(5, 11, "b")?;
        dispatcher.next_ordinal = Some(u64::MAX);
        let mut plan = FaultPlan::new();
        plan.schedule(1, FaultPoint::CallbackDuplicate)?;
        let mut injector = plan.into_injector();

        assert!(matches!(
            dispatcher.deliver_due(5, &mut injector, 1),
            Err(SimError::SequenceExhausted("callback"))
        ));
        assert_eq!(dispatcher.pending_len(), 2);
        assert!(injector.would_trigger(1, FaultPoint::CallbackDuplicate));
        Ok(())
    }

    #[test]
    fn callback_batch_limit_keeps_unfinished_callbacks_queued() -> Result<(), SimError> {
        let mut dispatcher = CallbackDispatcher::new(2)?;
        for callback_id in 0_u64..64 {
            dispatcher.schedule(10, callback_id, callback_id)?;
        }
        let mut injector = FaultPlan::new().into_injector();
        let first = dispatcher.deliver_due(10, &mut injector, 1)?;
        assert_eq!(first.len(), 2);
        assert_eq!(dispatcher.pending_len(), 62);
        let remaining = dispatcher.deliver_due(10, &mut injector, 1)?;
        assert_eq!(remaining.len(), 2);
        assert_eq!(dispatcher.pending_len(), 60);
        Ok(())
    }
}
