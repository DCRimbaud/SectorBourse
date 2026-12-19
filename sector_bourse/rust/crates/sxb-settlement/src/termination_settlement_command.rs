//! NPC 多头股票现金终止结算的不可变 generation 绑定命令。
//!
//! 命令携带幂等身份、公司/标的/事件/计划/价格引用、账户、数量和 tick 栅栏。构造校验所有标识、
//! 范围、哈希和 generation 一致性，命令哈希只由规范字段推导。
//!
//! 本模块只保存命令，不执行结算、不读取公司或持仓权威，也不写 StateStore。Corporate owner
//! 不得自行重算或伪造 settlement 命令哈希，必须使用本 owner 的构造器和编解码器。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_types::GenerationId;

use super::SettlementError;

/// 不可变命令用于一个 NPC 多头-股票现金-仅终止批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationSettlementCommandV1 {
    idempotency_key: String,
    account_id: String,
    company_id: String,
    instrument_id: String,
    plan_id: String,
    quote_id: String,
    quote_hash: String,
    expected_company_state_hash: String,
    expected_market_evidence_hash: String,
    expected_generation_id: GenerationId,
    settlement_game_day: u64,
    state_generation: u64,
    command_hash: String,
}

impl TerminationSettlementCommandV1 {
    /// 创建一个栅栏完整的终止结算命令。
    ///
    /// # 错误
    ///
    /// 无效标识符、哈希或有符号 64 位整数溢出时返回错误。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        idempotency_key: String,
        account_id: String,
        company_id: String,
        instrument_id: String,
        plan_id: String,
        quote_id: String,
        quote_hash: String,
        expected_company_state_hash: String,
        expected_market_evidence_hash: String,
        expected_generation_id: GenerationId,
        settlement_game_day: u64,
        state_generation: u64,
    ) -> Result<Self, SettlementError> {
        if settlement_game_day > i64::MAX as u64 || state_generation > i64::MAX as u64 {
            return Err(SettlementError::new(
                "settlement day or generation exceeds a Java long",
            ));
        }
        let mut command = Self {
            idempotency_key: require_identifier(idempotency_key, "idempotency_key", 256)?,
            account_id: require_identifier(account_id, "account_id", 64)?,
            company_id: require_identifier(company_id, "company_id", 128)?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            plan_id: require_identifier(plan_id, "plan_id", 160)?,
            quote_id: require_identifier(quote_id, "quote_id", 160)?,
            quote_hash: require_hash(quote_hash, "quote_hash")?,
            expected_company_state_hash: require_hash(
                expected_company_state_hash,
                "expected_company_state_hash",
            )?,
            expected_market_evidence_hash: require_hash(
                expected_market_evidence_hash,
                "expected_market_evidence_hash",
            )?,
            expected_generation_id,
            settlement_game_day,
            state_generation,
            command_hash: String::new(),
        };
        command.command_hash = command.compute_hash()?;
        Ok(command)
    }

    /// 重新计算规范命令哈希。
    pub fn recompute_hash(&self) -> Result<String, SettlementError> {
        self.compute_hash()
    }

    /// 返回稳定幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回所属账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回 NPC 公司身份。
    #[must_use]
    pub fn company_id(&self) -> &str {
        &self.company_id
    }

    /// 返回股票标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回已签发计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回已提交报价身份。
    #[must_use]
    pub fn quote_id(&self) -> &str {
        &self.quote_id
    }

    /// 返回预期报价哈希。
    #[must_use]
    pub fn quote_hash(&self) -> &str {
        &self.quote_hash
    }

    /// 返回预期公司状态哈希。
    #[must_use]
    pub fn expected_company_state_hash(&self) -> &str {
        &self.expected_company_state_hash
    }

    /// 返回预期市场-证据哈希。
    #[must_use]
    pub fn expected_market_evidence_hash(&self) -> &str {
        &self.expected_market_evidence_hash
    }

    /// 返回预期保存代。
    #[must_use]
    pub const fn expected_generation_id(&self) -> GenerationId {
        self.expected_generation_id
    }

    /// 返回结算游戏日。
    #[must_use]
    pub const fn settlement_game_day(&self) -> u64 {
        self.settlement_game_day
    }

    /// 返回执行代。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    /// 返回规范命令哈希。
    #[must_use]
    pub fn command_hash(&self) -> &str {
        &self.command_hash
    }

    fn compute_hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer("NPC_TERMINATION_SETTLEMENT_COMMAND_V2")?;
        text(&mut writer, &self.idempotency_key)?;
        text(&mut writer, &self.account_id)?;
        text(&mut writer, &self.company_id)?;
        text(&mut writer, &self.instrument_id)?;
        text(&mut writer, &self.plan_id)?;
        text(&mut writer, &self.quote_id)?;
        text(&mut writer, &self.quote_hash)?;
        text(&mut writer, &self.expected_company_state_hash)?;
        text(&mut writer, &self.expected_market_evidence_hash)?;
        text(&mut writer, &self.expected_generation_id.to_string())?;
        text(&mut writer, &self.settlement_game_day.to_string())?;
        text(&mut writer, &self.state_generation.to_string())?;
        Ok(writer.finish_hex())
    }
}

fn writer(domain: &str) -> Result<CanonicalWriter, SettlementError> {
    CanonicalWriter::new(domain).map_err(|failure| SettlementError::new(failure.to_string()))
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), SettlementError> {
    writer
        .text(value)
        .map_err(|failure| SettlementError::new(failure.to_string()))
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, SettlementError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain visible ASCII without spaces and within length limits"
        )));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, SettlementError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain 64 lower-case hexadecimal digits"
        )));
    }
    Ok(value)
}
