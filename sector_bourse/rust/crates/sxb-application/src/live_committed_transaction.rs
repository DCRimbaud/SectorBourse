//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/live_committed_transaction.rs
//! Crate：sxb-application
//!
//! 职责：
//!   为 live handle 的全部业务 owner 计算一个版本化、领域分离的 committed state hash。
//!
//! 边界与不变量：
//!   所有摘要输入必须是小写 64 位 SHA-256；仅当所有侧域都未安装时，外层摘要保持等于核心
//!   runtime 摘要，以兼容已有纯股票快照。任一侧域存在时，摘要同时绑定全部六个域。
//!
//! 失败语义：
//!   任一输入不是规范哈希或规范写入溢出时返回 CanonicalError，调用方不得发布候选。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use sxb_canonical::{CanonicalError, CanonicalWriter};

const LIVE_COMMITTED_STATE_HASH_DOMAIN: &str = "SECTOR_BOURSE_LIVE_COMMITTED_TRANSACTION_STATE_V1";
const LIVE_COMMITTED_STATE_HASH_VERSION: u32 = 1;

/// 计算 live handle 的跨域 committed state hash。
///
/// `runtime_state_hash` 始终必填；五个可选摘要分别对应产品目录、商品报价、基金 runtime、
/// 分红 runtime 和公司生命周期。所有侧域都为空时返回核心 runtime 哈希原值，避免改写纯股票
/// 旧快照语义。
#[allow(clippy::too_many_arguments)]
pub fn live_committed_state_hash(
    runtime_state_hash: &str,
    product_catalog_state_hash: Option<&str>,
    product_quotes_state_hash: Option<&str>,
    fund_runtime_state_hash: Option<&str>,
    dividend_runtime_state_hash: Option<&str>,
    company_lifecycle_state_hash: Option<&str>,
) -> Result<String, CanonicalError> {
    let mut validation = CanonicalWriter::new(LIVE_COMMITTED_STATE_HASH_DOMAIN)?;
    validation.hash_reference("runtime", runtime_state_hash)?;
    if product_catalog_state_hash.is_none()
        && product_quotes_state_hash.is_none()
        && fund_runtime_state_hash.is_none()
        && dividend_runtime_state_hash.is_none()
        && company_lifecycle_state_hash.is_none()
    {
        return Ok(runtime_state_hash.to_owned());
    }

    let mut writer = CanonicalWriter::new(LIVE_COMMITTED_STATE_HASH_DOMAIN)?;
    writer.unsigned_int("version", LIVE_COMMITTED_STATE_HASH_VERSION)?;
    writer.hash_reference("runtime", runtime_state_hash)?;
    writer.optional_hash_reference("productCatalog", product_catalog_state_hash)?;
    writer.optional_hash_reference("productQuotes", product_quotes_state_hash)?;
    writer.optional_hash_reference("fundRuntime", fund_runtime_state_hash)?;
    writer.optional_hash_reference("dividendRuntime", dividend_runtime_state_hash)?;
    writer.optional_hash_reference("companyLifecycle", company_lifecycle_state_hash)?;
    Ok(writer.finish_hex())
}

#[cfg(test)]
mod tests {
    use super::live_committed_state_hash;

    const RUNTIME: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const CATALOG: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const QUOTES: &str = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    const FUND: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    const DIVIDEND: &str = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee";
    const COMPANY: &str = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    #[test]
    fn pure_runtime_hash_remains_backward_compatible() {
        assert_eq!(
            live_committed_state_hash(RUNTIME, None, None, None, None, None),
            Ok(RUNTIME.to_owned())
        );
    }

    #[test]
    fn any_side_domain_is_bound_into_one_versioned_digest() {
        let with_catalog =
            live_committed_state_hash(RUNTIME, Some(CATALOG), None, None, None, None);
        let with_dividend =
            live_committed_state_hash(RUNTIME, None, None, None, Some(DIVIDEND), None);
        let with_company =
            live_committed_state_hash(RUNTIME, None, None, None, None, Some(COMPANY));
        let all = live_committed_state_hash(
            RUNTIME,
            Some(CATALOG),
            Some(QUOTES),
            Some(FUND),
            Some(DIVIDEND),
            Some(COMPANY),
        );
        assert!(with_catalog.is_ok());
        assert!(with_dividend.is_ok());
        assert!(with_company.is_ok());
        assert!(all.is_ok());
        if let (Ok(catalog), Ok(dividend), Ok(company), Ok(combined)) =
            (with_catalog, with_dividend, with_company, all)
        {
            assert_ne!(catalog, RUNTIME);
            assert_ne!(catalog, dividend);
            assert_ne!(company, dividend);
            assert_eq!(combined.len(), 64);
            assert_ne!(combined, catalog);
            assert_ne!(combined, dividend);
            assert_ne!(combined, company);
        }
    }

    #[test]
    fn domain_order_and_presence_change_the_digest() {
        let catalog_only =
            live_committed_state_hash(RUNTIME, Some(CATALOG), None, None, None, None);
        let quotes_only = live_committed_state_hash(RUNTIME, None, Some(CATALOG), None, None, None);
        assert!(catalog_only.is_ok());
        assert!(quotes_only.is_ok());
        if let (Ok(left), Ok(right)) = (catalog_only, quotes_only) {
            assert_ne!(left, right);
        }
    }

    #[test]
    fn invalid_hash_reference_is_rejected() {
        assert!(live_committed_state_hash("not-a-hash", None, None, None, None, None).is_err());
        assert!(live_committed_state_hash(RUNTIME, Some("abc"), None, None, None, None).is_err());
    }
}
