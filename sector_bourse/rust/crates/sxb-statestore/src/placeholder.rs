//! StateStore 六域占位符载荷和 generation 绑定哈希。
//! 边界：只为无自有 schema 的域生成严格兼容占位文本，不写物理映射。
//! 风险：域后缀、schema、编码版本和哈希必须与冻结清单描述符一致。

use super::{error, lower_hex, StateStoreError, StateStoreErrorCode};
use serde::Deserialize;
use sha2::{Digest, Sha256};
use sxb_types::GenerationId;

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;
const HASH_DOMAIN: &str = "SXB_RUNTIME_DOMAIN_PLACEHOLDER_V1";

/// 规范 generation 域及其必需 part 规则。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum GenerationDomain {
    /// 市场、价格、指数、新闻和采样状态。
    Market,
    /// 现金, 持仓, 订单, reservations, 且账户 projections。
    Accounts,
    /// System 且玩家-公司 static 且价格状态。
    Companies,
    /// 公司行动、托管、披露、审计和锁定期。
    Corporate,
    /// 可选 charts, fills, 且账户-curve 历史。
    History,
    /// 保存, migration, wallet, 账本, 且幂等证据。
    Journal,
}

impl GenerationDomain {
    /// 返回规范小写键 suffix。
    #[must_use]
    pub const fn key_suffix(self) -> &'static str {
        match self {
            Self::Market => "market",
            Self::Accounts => "accounts",
            Self::Companies => "companies",
            Self::Corporate => "corporate",
            Self::History => "history",
            Self::Journal => "journal",
        }
    }

    /// 判断每个代必须 contain 此域。
    #[must_use]
    pub const fn is_required(self) -> bool {
        !matches!(self, Self::History)
    }

    /// 构建规范物理键用于一个代。
    #[must_use]
    pub fn key(self, generation_id: GenerationId) -> String {
        format!("sector_bourse.gen.{}.{}", generation_id, self.key_suffix())
    }

    /// 解析一个精确持久化键 suffix。
    #[must_use]
    pub fn from_key_suffix(value: &str) -> Option<Self> {
        match value {
            "market" => Some(Self::Market),
            "accounts" => Some(Self::Accounts),
            "companies" => Some(Self::Companies),
            "corporate" => Some(Self::Corporate),
            "history" => Some(Self::History),
            "journal" => Some(Self::Journal),
            _ => None,
        }
    }
}

/// 不可变规范占位符载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DomainPlaceholderV1 {
    domain: GenerationDomain,
    state_hash: String,
}

impl DomainPlaceholderV1 {
    /// 创建一个已校验占位符用于代 域。
    pub fn new(domain: GenerationDomain) -> Result<Self, StateStoreError> {
        Ok(Self {
            domain,
            state_hash: compute_hash(domain),
        })
    }

    /// 返回表示域。
    #[must_use]
    pub const fn domain(&self) -> GenerationDomain {
        self.domain
    }

    /// 返回 prefixed 规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// 编码一个精确规范占位符 JSON 文档。
pub fn encode_domain_placeholder(domain: GenerationDomain) -> Result<String, StateStoreError> {
    let value = DomainPlaceholderV1::new(domain)?;
    Ok(format!(
        "{{\"schema_version\":1,\"canonical_encoding_version\":1,\"domain\":\"{}\",\"state_hash\":\"{}\"}}",
        value.domain.key_suffix(),
        value.state_hash
    ))
}

/// 解码且 验证一个精确规范占位符用于预期域。
pub fn decode_domain_placeholder(
    source: &str,
    expected_domain: GenerationDomain,
) -> Result<DomainPlaceholderV1, StateStoreError> {
    let document: PlaceholderDocument = serde_json::from_str(source)
        .map_err(|failure| error(StateStoreErrorCode::InvalidJson, failure.to_string()))?;
    if document.schema_version != SCHEMA_VERSION
        || document.canonical_encoding_version != CANONICAL_ENCODING_VERSION
    {
        return Err(error(
            StateStoreErrorCode::InvalidField,
            "placeholder schema version mismatch",
        ));
    }
    let domain = GenerationDomain::from_key_suffix(&document.domain).ok_or_else(|| {
        error(
            StateStoreErrorCode::InvalidField,
            "placeholder domain is unknown",
        )
    })?;
    if domain != expected_domain {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "placeholder domain differs from expected domain",
        ));
    }
    let value = DomainPlaceholderV1::new(domain)?;
    if document.state_hash != value.state_hash || encode_domain_placeholder(domain)? != source {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            "placeholder hash or canonical JSON mismatch",
        ));
    }
    Ok(value)
}

fn compute_hash(domain: GenerationDomain) -> String {
    let text = format!(
        "{HASH_DOMAIN}|{}|{SCHEMA_VERSION}|{CANONICAL_ENCODING_VERSION}",
        domain.key_suffix()
    );
    format!("sha256:{}", lower_hex(Sha256::digest(text.as_bytes())))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PlaceholderDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    domain: String,
    state_hash: String,
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str =
        include_str!("../../../fixtures/statestore/history-placeholder-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    #[test]
    fn history_placeholder_matches_java_exactly() -> Result<(), Box<dyn std::error::Error>> {
        let encoded = encode_domain_placeholder(GenerationDomain::History)?;
        assert_eq!(encoded, value("json")?);
        let decoded = decode_domain_placeholder(&encoded, GenerationDomain::History)?;
        assert_eq!(decoded.domain(), GenerationDomain::History);
        assert_eq!(decoded.state_hash(), value("stateHash")?);
        assert_eq!(
            GenerationDomain::History.key(GenerationId::parse("0000000001")?),
            "sector_bourse.gen.0000000001.history"
        );
        Ok(())
    }

    #[test]
    fn placeholder_rejects_wrong_domain_and_tampering() -> Result<(), Box<dyn std::error::Error>> {
        let encoded = encode_domain_placeholder(GenerationDomain::History)?;
        assert!(decode_domain_placeholder(&encoded, GenerationDomain::Journal).is_err());
        assert!(decode_domain_placeholder(
            &encoded.replace("history", "journal"),
            GenerationDomain::Journal
        )
        .is_err());
        assert!(
            decode_domain_placeholder(&format!(" {encoded}"), GenerationDomain::History).is_err()
        );
        Ok(())
    }
}
