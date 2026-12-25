//! 公司历史新闻档案的无状态 ABI153 聚合投影。
//!
//! 职责：把生成请求映射到 `sxb-application` 的单一档案核心，并返回规范条目、
//! `stateHash`、公司筛选与分页结果。
//! 边界：不读取 live handle、游戏对象、存档、UI 状态或本地缓存；Java 只负责 DTO 传输。

use serde::{Deserialize, Serialize};
use sxb_application::{
    CompanyNewsArchiveEntryV1, CompanyNewsArchiveErrorV1, CompanyNewsArchiveSnapshotV1,
};

const SCHEMA_VERSION: u32 = 1;
const KIND_PROJECT_ENTRY: &str = "PROJECT_ENTRY";
const KIND_PROJECT_ARCHIVE: &str = "PROJECT_ARCHIVE";
const KIND_PROJECT_COMPANY_ENTRIES: &str = "PROJECT_COMPANY_ENTRIES";
const KIND_PROJECT_PAGE: &str = "PROJECT_PAGE";
const DIAGNOSTIC_SCHEMA: &str = "SXB-COMPANY-NEWS-ARCHIVE-SCHEMA";
const DIAGNOSTIC_KIND: &str = "SXB-COMPANY-NEWS-ARCHIVE-KIND";

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ArchiveRequest {
    pub(super) schema_version: u32,
    pub(super) kind: String,
    pub(super) entries: Vec<EntryRequest>,
    pub(super) company_id: String,
    pub(super) requested_page: i32,
    pub(super) page_size: i32,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct EntryRequest {
    pub(super) company_id: String,
    pub(super) market_id: String,
    pub(super) game_day: i64,
    pub(super) tick: i64,
    pub(super) kind: String,
    pub(super) source_id: String,
    pub(super) source_hash: String,
    pub(super) signal_kind: String,
    pub(super) has_effective_pressure_delta_bps: bool,
    pub(super) effective_pressure_delta_bps: i64,
    pub(super) lifecycle_reason: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct EntryResponse {
    pub(super) entry_id: String,
    pub(super) company_id: String,
    pub(super) market_id: String,
    pub(super) game_day: i64,
    pub(super) tick: i64,
    pub(super) kind: String,
    pub(super) source_id: String,
    pub(super) source_hash: String,
    pub(super) signal_kind: String,
    pub(super) has_effective_pressure_delta_bps: bool,
    pub(super) effective_pressure_delta_bps: i64,
    pub(super) lifecycle_reason: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ArchiveResponse {
    pub(super) schema_version: u32,
    pub(super) status: &'static str,
    pub(super) diagnostic_code: Option<&'static str>,
    pub(super) state_hash: String,
    pub(super) entry_count: i32,
    pub(super) entries: Vec<EntryResponse>,
    pub(super) page_index: i32,
    pub(super) page_count: i32,
    pub(super) total_rows: i32,
    pub(super) rows: Vec<EntryResponse>,
}

impl ArchiveResponse {
    fn projected() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            ..Self::default()
        }
    }

    fn invalid(code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(code),
            ..Self::default()
        }
    }

    fn with_archive(
        snapshot: &CompanyNewsArchiveSnapshotV1,
    ) -> Result<Self, CompanyNewsArchiveErrorV1> {
        let mut response = Self::projected();
        response.state_hash = snapshot.state_hash().to_owned();
        response.entry_count = i32::try_from(snapshot.entries().len())
            .map_err(|_| CompanyNewsArchiveErrorV1::InvalidPage)?;
        Ok(response)
    }
}

pub(crate) fn project_typed(request: ArchiveRequest) -> ArchiveResponse {
    if request.schema_version != SCHEMA_VERSION {
        return ArchiveResponse::invalid(DIAGNOSTIC_SCHEMA);
    }
    let entries = match decode_entries(&request.entries) {
        Ok(entries) => entries,
        Err(error) => return ArchiveResponse::invalid(error.diagnostic_code()),
    };
    let snapshot = match CompanyNewsArchiveSnapshotV1::new(entries) {
        Ok(snapshot) => snapshot,
        Err(error) => return ArchiveResponse::invalid(error.diagnostic_code()),
    };
    match request.kind.as_str() {
        KIND_PROJECT_ENTRY => {
            if snapshot.entries().len() != 1 {
                return ArchiveResponse::invalid(
                    CompanyNewsArchiveErrorV1::InvalidEntry.diagnostic_code(),
                );
            }
            let mut response = match ArchiveResponse::with_archive(&snapshot) {
                Ok(response) => response,
                Err(error) => return ArchiveResponse::invalid(error.diagnostic_code()),
            };
            response.entries = snapshot.entries().iter().map(entry_response).collect();
            response
        }
        KIND_PROJECT_ARCHIVE => {
            let mut response = match ArchiveResponse::with_archive(&snapshot) {
                Ok(response) => response,
                Err(error) => return ArchiveResponse::invalid(error.diagnostic_code()),
            };
            response.entries = snapshot.entries().iter().map(entry_response).collect();
            response
        }
        KIND_PROJECT_COMPANY_ENTRIES => {
            let mut response = match ArchiveResponse::with_archive(&snapshot) {
                Ok(response) => response,
                Err(error) => return ArchiveResponse::invalid(error.diagnostic_code()),
            };
            let rows = snapshot.entries_for_company(&request.company_id);
            response.total_rows = match i32::try_from(rows.len()) {
                Ok(total) => total,
                Err(_) => {
                    return ArchiveResponse::invalid(
                        CompanyNewsArchiveErrorV1::InvalidPage.diagnostic_code(),
                    )
                }
            };
            response.page_count = 1;
            response.rows = rows.iter().map(entry_response).collect();
            response
        }
        KIND_PROJECT_PAGE => {
            let page = match snapshot.page_for_company(
                &request.company_id,
                request.requested_page,
                request.page_size,
            ) {
                Ok(page) => page,
                Err(error) => return ArchiveResponse::invalid(error.diagnostic_code()),
            };
            let mut response = match ArchiveResponse::with_archive(&snapshot) {
                Ok(response) => response,
                Err(error) => return ArchiveResponse::invalid(error.diagnostic_code()),
            };
            response.page_index = page.page_index();
            response.page_count = page.page_count();
            response.total_rows = page.total_rows();
            response.rows = page.rows().iter().map(entry_response).collect();
            response
        }
        _ => ArchiveResponse::invalid(DIAGNOSTIC_KIND),
    }
}

fn decode_entries(
    requests: &[EntryRequest],
) -> Result<Vec<CompanyNewsArchiveEntryV1>, CompanyNewsArchiveErrorV1> {
    requests
        .iter()
        .map(|entry| {
            CompanyNewsArchiveEntryV1::new(
                entry.company_id.clone(),
                optional_text(&entry.market_id),
                entry.game_day,
                entry.tick,
                &entry.kind,
                entry.source_id.clone(),
                entry.source_hash.clone(),
                optional_text(&entry.signal_kind),
                entry
                    .has_effective_pressure_delta_bps
                    .then_some(entry.effective_pressure_delta_bps),
                optional_text(&entry.lifecycle_reason),
            )
        })
        .collect()
}

fn optional_text(value: &str) -> Option<String> {
    if value.is_empty() {
        None
    } else {
        Some(value.to_owned())
    }
}

fn entry_response(entry: &CompanyNewsArchiveEntryV1) -> EntryResponse {
    EntryResponse {
        entry_id: entry.entry_id().to_owned(),
        company_id: entry.company_id().to_owned(),
        market_id: entry.market_id().unwrap_or("").to_owned(),
        game_day: entry.game_day(),
        tick: entry.tick(),
        kind: entry.kind().as_str().to_owned(),
        source_id: entry.source_id().to_owned(),
        source_hash: entry.source_hash().to_owned(),
        signal_kind: entry.signal_kind().unwrap_or("").to_owned(),
        has_effective_pressure_delta_bps: entry.effective_pressure_delta_bps().is_some(),
        effective_pressure_delta_bps: entry.effective_pressure_delta_bps().unwrap_or(0),
        lifecycle_reason: entry.lifecycle_reason().unwrap_or("").to_owned(),
    }
}

// @sxb-wire-bindings-begin live_runtime_company_news_archive.rs
#[path = "wire_generated/live_runtime_company_news_archive.rs"]
mod _sxb_wire_generated_live_runtime_company_news_archive;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_news_archive::*;
// @sxb-wire-bindings-end live_runtime_company_news_archive.rs

#[cfg(test)]
mod tests {
    use super::{
        project_typed, ArchiveRequest, EntryRequest, KIND_PROJECT_ARCHIVE, KIND_PROJECT_PAGE,
        SCHEMA_VERSION,
    };

    fn hash(value: usize) -> String {
        format!("{value:064x}")
    }

    fn entry(company: &str, day: i64, tick: i64, source: usize) -> EntryRequest {
        EntryRequest {
            company_id: company.to_owned(),
            market_id: "market-a".to_owned(),
            game_day: day,
            tick,
            kind: "PUBLIC_SIGNAL".to_owned(),
            source_id: format!("signal-{source}"),
            source_hash: hash(source + 1),
            signal_kind: "COMMODITY_DEFICIT".to_owned(),
            has_effective_pressure_delta_bps: true,
            effective_pressure_delta_bps: -100 + source as i64,
            lifecycle_reason: String::new(),
        }
    }

    #[test]
    fn projects_sorted_archive_and_paginates_by_company() {
        let response = project_typed(ArchiveRequest {
            schema_version: SCHEMA_VERSION,
            kind: KIND_PROJECT_ARCHIVE.to_owned(),
            entries: vec![
                entry("company-a", 10, 0, 1),
                entry("company-b", 12, 0, 2),
                entry("company-a", 11, 0, 3),
            ],
            company_id: String::new(),
            requested_page: 0,
            page_size: 0,
        });
        assert_eq!(response.status, "PROJECTED");
        assert_eq!(response.entry_count, 3);
        assert_eq!(response.entries[0].company_id, "company-a");
        assert_eq!(response.entries[0].game_day, 11);
        assert_eq!(response.entries[1].game_day, 10);
        assert_eq!(response.entries[2].company_id, "company-b");
        assert_eq!(
            response.entries[0].entry_id,
            format!("company-a:PUBLIC_SIGNAL:{}", hash(4))
        );

        let page = project_typed(ArchiveRequest {
            schema_version: SCHEMA_VERSION,
            kind: KIND_PROJECT_PAGE.to_owned(),
            entries: vec![
                entry("company-a", 10, 0, 1),
                entry("company-a", 11, 0, 3),
                entry("company-b", 12, 0, 2),
            ],
            company_id: "company-a".to_owned(),
            requested_page: i32::MAX,
            page_size: 1,
        });
        assert_eq!(page.status, "PROJECTED");
        assert_eq!(page.page_index, 1);
        assert_eq!(page.page_count, 2);
        assert_eq!(page.total_rows, 2);
        assert_eq!(page.rows.len(), 1);
        assert_eq!(page.rows[0].game_day, 10);
    }

    #[test]
    fn rejects_diagnostic_closures_without_panicking() {
        let duplicate = project_typed(ArchiveRequest {
            schema_version: SCHEMA_VERSION,
            kind: KIND_PROJECT_ARCHIVE.to_owned(),
            entries: vec![entry("company-a", 10, 0, 1), entry("company-a", 8, 0, 1)],
            company_id: String::new(),
            requested_page: 0,
            page_size: 0,
        });
        assert_eq!(duplicate.status, "INVALID_INPUT");
        assert_eq!(
            duplicate.diagnostic_code,
            Some("SXB-COMPANY-NEWS-ARCHIVE-DUPLICATE")
        );

        let page = project_typed(ArchiveRequest {
            schema_version: SCHEMA_VERSION,
            kind: KIND_PROJECT_PAGE.to_owned(),
            entries: Vec::new(),
            company_id: "company-a".to_owned(),
            requested_page: 0,
            page_size: 0,
        });
        assert_eq!(page.status, "INVALID_INPUT");
        assert_eq!(page.diagnostic_code, Some("SXB-COMPANY-NEWS-ARCHIVE-PAGE"));
    }
}
