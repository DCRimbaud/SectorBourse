//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/tests/common/mod.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   提供确定性的 v3 完整文本和单字段反例，供预检契约测试使用。
//!
//! 边界与不变量：
//!   夹具只保存在内存中，通过精确文本替换维持 JSON 结构，不访问文件或持久化状态。
//!
//! 已知风险：
//!   修改完整文本时必须同步核对所有依赖路径、数值和条件默认值断言。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

pub const COMPLETE: &str = include_str!("../../../../fixtures/legacy/legacy-v3-complete-v1.json");

pub fn complete() -> String {
    COMPLETE.to_owned()
}

pub fn replace_once(source: &str, from: &str, to: &str) -> Result<String, String> {
    if source.matches(from).count() != 1 {
        return Err(format!("marker must occur exactly once: {from}"));
    }
    Ok(source.replacen(from, to, 1))
}

pub fn missing_root_field(field: &str) -> Result<String, String> {
    let source = complete();
    if field == "listed" {
        return remove_root_range(&source, "  \"listed\": [\n", "  \"delisted\": [],\n");
    }
    if field == "account" {
        return remove_root_range(&source, "  \"account\": {\n", "  \"markets\": {},\n");
    }
    if field == "founder" {
        return replace_once(
            &source,
            ",\n  \"founder\": {\"pending\": [], \"since\": {\"company:aurora\": 3}, \"ban\": {\"energy\": 9}}\n",
            "\n",
        );
    }
    let marker = match field {
        "version" => "  \"version\": 3,\n",
        "seed" => "  \"seed\": 424242,\n",
        "day" => "  \"day\": 17,\n",
        "moment" => "  \"moment\": 123456789,\n",
        "started" => "  \"started\": true,\n",
        "startTs" => "  \"startTs\": 1000000,\n",
        "startFrac" => "  \"startFrac\": 0.25,\n",
        "startCycle" => "  \"startCycle\": 2,\n",
        "startMonth" => "  \"startMonth\": 6,\n",
        "startDay" => "  \"startDay\": 12,\n",
        "revenueMode" => "  \"revenueMode\": \"market\",\n",
        "delisted" => "  \"delisted\": [],\n",
        "revEma" => "  \"revEma\": {\"AUR\": 12.5},\n",
        "profitEma" => "  \"profitEma\": {\"AUR\": 1.25},\n",
        "totalEma" => "  \"totalEma\": {\"index:total\": 100.5},\n",
        "playerEma" => "  \"playerEma\": {\"AUR\": 2.5},\n",
        "revLong" => "  \"revLong\": {\"AUR\": 11.5},\n",
        "profitLong" => "  \"profitLong\": {\"AUR\": 1.1},\n",
        "sectorRevLong" => "  \"sectorRevLong\": {\"energy\": 22.5},\n",
        "sectorProfitLong" => "  \"sectorProfitLong\": {\"energy\": 2.25},\n",
        "streaks" => "  \"streaks\": {\"AUR\": [2, -1]},\n",
        "owners" => "  \"owners\": {\"colony:aurora\": \"hegemony\"},\n",
        "codes" => "  \"codes\": [\"AUR\", \"指数\"],\n",
        "news" => "  \"news\": [],\n",
        "markets" => "  \"markets\": {},\n",
        _ => return Err(format!("unknown root field: {field}")),
    };
    replace_once(&source, marker, "")
}

fn remove_root_range(source: &str, start_marker: &str, end_marker: &str) -> Result<String, String> {
    let start = source
        .find(start_marker)
        .ok_or_else(|| format!("missing range start: {start_marker}"))?;
    let content_start = start
        .checked_add(start_marker.len())
        .ok_or_else(|| format!("range start overflow: {start_marker}"))?;
    let end = source[content_start..]
        .find(end_marker)
        .and_then(|offset| content_start.checked_add(offset))
        .ok_or_else(|| format!("missing range end: {end_marker}"))?;
    Ok(format!("{}{}", &source[..start], &source[end..]))
}

pub fn non_public_company() -> Result<String, String> {
    replace_once(
        &complete(),
        concat!(
            "      \"ipo\": 20,\n",
            "      \"float\": 0.4,\n",
            "      \"offerDay\": 10,\n",
            "      \"paid\": 500,\n",
            "      \"raised\": 8000000,\n",
            "      \"base\": 120000,\n",
            "      \"report\": 0.8,\n",
            "      \"shell\": 2,\n",
            "      \"period\": 4,\n",
            "      \"offerBan\": 9,\n",
            "      \"withheld\": [[1, 100], [2, 25.5]]\n"
        ),
        "      \"ipo\": 20\n",
    )
}

pub fn public_company_missing_field(field: &str) -> Result<String, String> {
    let source = complete();
    if field == "withheld" {
        return replace_once(
            &source,
            ",\n      \"withheld\": [[1, 100], [2, 25.5]]\n",
            "\n",
        );
    }
    let marker = match field {
        "float" => "      \"float\": 0.4,\n",
        "offerDay" => "      \"offerDay\": 10,\n",
        "paid" => "      \"paid\": 500,\n",
        "raised" => "      \"raised\": 8000000,\n",
        "base" => "      \"base\": 120000,\n",
        "report" => "      \"report\": 0.8,\n",
        "shell" => "      \"shell\": 2,\n",
        "period" => "      \"period\": 4,\n",
        "offerBan" => "      \"offerBan\": 9,\n",
        _ => return Err(format!("unknown public company field: {field}")),
    };
    replace_once(&source, marker, "")
}

pub fn mixed_public_company_without_float() -> Result<String, String> {
    replace_once(&complete(), "      \"float\": 0.4,\n", "")
}

pub fn multiple_pending_offers() -> Result<String, String> {
    replace_once(
        &complete(),
        "\"pending\": []",
        concat!(
            "\"pending\": [",
            "{\"key\":\"company:aurora\",\"sector\":\"energy\",\"fraction\":0.25,",
            "\"total\":1000000,\"float\":250000,\"fair\":24.5,\"price\":20,",
            "\"gross\":5000000,\"fee\":250000,\"net\":4750000,\"applied\":10,\"list\":12},",
            "{\"key\":\"company:helios\",\"sector\":\"industry\",\"fraction\":0.1,",
            "\"total\":2000000,\"float\":200000,\"fair\":30,\"price\":28,",
            "\"gross\":5600000,\"fee\":280000,\"net\":5320000,\"applied\":11,\"list\":13}",
            "]"
        ),
    )
}

pub fn pending_day(field: &str, value: i32) -> Result<String, String> {
    let original = match field {
        "applied" => 10,
        "list" => 12,
        _ => return Err(format!("unknown pending day field: {field}")),
    };
    replace_once(
        &multiple_pending_offers()?,
        &format!("\"{field}\":{original}"),
        &format!("\"{field}\":{value}"),
    )
}

pub fn unknown_fields() -> Result<String, String> {
    let source = multiple_pending_offers()?;
    let source = replace_once(
        &source,
        "\"version\": 3,",
        "\"version\": 3,\n  \"futureRootField\": true,",
    )?;
    let source = replace_once(
        &source,
        "\"news\": []",
        concat!(
            "\"news\": [{\"day\": 17, \"type\": \"news\", \"code\": \"AUR\", ",
            "\"zh\": \"新闻\", \"en\": \"News\", \"futureNewsField\": true}]"
        ),
    )?;
    let source = replace_once(
        &source,
        "\"listed\": 3,",
        "\"futureCompanyField\": \"kept as evidence\",\n      \"listed\": 3,",
    )?;
    let source = replace_once(
        &source,
        "\"account\": {",
        "\"account\": {\n    \"futureAccountField\": true,",
    )?;
    let source = replace_once(
        &source,
        concat!(
            "      {\n        \"key\": \"company:aurora\",\n",
            "        \"code\": \"AUR\",\n        \"shares\": -4,"
        ),
        concat!(
            "      {\n        \"futurePositionField\": true,\n",
            "        \"key\": \"company:aurora\",\n",
            "        \"code\": \"AUR\",\n        \"shares\": -4,"
        ),
    )?;
    let source = replace_once(
        &source,
        "      {\n        \"id\": 7,",
        "      {\n        \"futureOrderField\": true,\n        \"id\": 7,",
    )?;
    let source = replace_once(
        &source,
        "      {\n        \"day\": 16,",
        "      {\n        \"futureTradeField\": true,\n        \"day\": 16,",
    )?;
    let source = replace_once(
        &source,
        "\"pending\": [{",
        "\"pending\": [{\"futurePendingField\": true, ",
    )?;
    let source = replace_once(
        &source,
        "  \"markets\": {}",
        "  \"markets\": {\"futureMarketField\": true}",
    )?;
    replace_once(
        &source,
        "  \"founder\": {\"pending\"",
        "  \"founder\": {\"futureFounderField\": true, \"pending\"",
    )
}
