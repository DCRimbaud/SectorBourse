//! 终端完整验收报告投影。
//!
//! 职责：规范化检查项、统计状态、生成自动通过/失败摘要和最终报告文档数据。
//! 边界：只消费显式检查与时间文本；不读取游戏、文件、日志或正式存档。

const EVIDENCE_DISPLAY_LIMIT: usize = 320;
const EVIDENCE_TRUNCATED_LIMIT: usize = EVIDENCE_DISPLAY_LIMIT - 3;

/// 验收检查状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AcceptanceCheckStatusV1 {
    /// 自动检查通过。
    Pass,
    /// 自动检查失败。
    Fail,
    /// 信息项。
    Info,
    /// 需要玩家手工确认。
    Manual,
}

impl AcceptanceCheckStatusV1 {
    /// 返回稳定枚举名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Pass => "PASS",
            Self::Fail => "FAIL",
            Self::Info => "INFO",
            Self::Manual => "MANUAL",
        }
    }
}

/// 单条检查的原始输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AcceptanceCheckInputV1 {
    /// 检查类别。
    pub category: String,
    /// 检查名称。
    pub name: String,
    /// 检查状态。
    pub status: AcceptanceCheckStatusV1,
    /// 可选短证据。
    pub evidence: Option<String>,
}

/// 已归一检查项。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AcceptanceCheckV1 {
    /// 去除首尾空白后的类别。
    pub category: String,
    /// 去除首尾空白后的名称。
    pub name: String,
    /// 检查状态。
    pub status: AcceptanceCheckStatusV1,
    /// 去换行并限制显示长度的证据。
    pub evidence: String,
    /// 单行玩家/日志紧凑文本。
    pub compact_text: String,
}

/// 报告投影失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AcceptanceReportErrorV1 {
    /// 会话标识为空。
    InvalidSessionId,
    /// 时间文本为空。
    InvalidTimestamp,
    /// 检查类别为空。
    InvalidCategory,
    /// 检查名称为空。
    InvalidName,
    /// 检查数量超出当前平台的 `usize` 范围。
    CountOverflow,
}

impl AcceptanceReportErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidSessionId => "SXB-ACCEPTANCE-SESSION",
            Self::InvalidTimestamp => "SXB-ACCEPTANCE-TIME",
            Self::InvalidCategory => "SXB-ACCEPTANCE-CATEGORY",
            Self::InvalidName => "SXB-ACCEPTANCE-NAME",
            Self::CountOverflow => "SXB-ACCEPTANCE-COUNT-OVERFLOW",
        }
    }
}

/// 完整报告的不可变投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AcceptanceReportProjectionV1 {
    /// 去除首尾空白后的会话标识。
    pub session_id: String,
    /// 开始时间文本。
    pub started_at: String,
    /// 完成时间文本。
    pub completed_at: String,
    /// 汇总结果。
    pub summary: String,
    /// 通过数。
    pub pass_count: usize,
    /// 失败数。
    pub fail_count: usize,
    /// 信息数。
    pub info_count: usize,
    /// 手工项数。
    pub manual_count: usize,
    /// 是否存在自动失败项。
    pub has_automated_failure: bool,
    /// 已归一检查；顺序与输入一致。
    pub checks: Vec<AcceptanceCheckV1>,
}

/// 归一单条检查项。
pub fn normalize_acceptance_check(
    input: &AcceptanceCheckInputV1,
) -> Result<AcceptanceCheckV1, AcceptanceReportErrorV1> {
    let category = require_text(&input.category, AcceptanceReportErrorV1::InvalidCategory)?;
    let name = require_text(&input.name, AcceptanceReportErrorV1::InvalidName)?;
    let evidence = bounded_evidence(input.evidence.as_deref());
    Ok(AcceptanceCheckV1 {
        compact_text: format!(
            "[{}] {}/{} {}",
            input.status.as_str(),
            category,
            name,
            evidence
        ),
        category,
        name,
        status: input.status,
        evidence,
    })
}

/// 归一全部检查并生成计数与摘要。
pub fn project_acceptance_report(
    session_id: &str,
    started_at: &str,
    completed_at: &str,
    checks: &[AcceptanceCheckInputV1],
) -> Result<AcceptanceReportProjectionV1, AcceptanceReportErrorV1> {
    let session_id = require_text(session_id, AcceptanceReportErrorV1::InvalidSessionId)?;
    let started_at = require_text(started_at, AcceptanceReportErrorV1::InvalidTimestamp)?;
    let completed_at = require_text(completed_at, AcceptanceReportErrorV1::InvalidTimestamp)?;
    let mut normalized = Vec::with_capacity(checks.len());
    let mut pass_count = 0_usize;
    let mut fail_count = 0_usize;
    let mut info_count = 0_usize;
    let mut manual_count = 0_usize;
    for check in checks {
        let check = normalize_acceptance_check(check)?;
        match check.status {
            AcceptanceCheckStatusV1::Pass => {
                pass_count = pass_count
                    .checked_add(1)
                    .ok_or(AcceptanceReportErrorV1::CountOverflow)?
            }
            AcceptanceCheckStatusV1::Fail => {
                fail_count = fail_count
                    .checked_add(1)
                    .ok_or(AcceptanceReportErrorV1::CountOverflow)?
            }
            AcceptanceCheckStatusV1::Info => {
                info_count = info_count
                    .checked_add(1)
                    .ok_or(AcceptanceReportErrorV1::CountOverflow)?
            }
            AcceptanceCheckStatusV1::Manual => {
                manual_count = manual_count
                    .checked_add(1)
                    .ok_or(AcceptanceReportErrorV1::CountOverflow)?
            }
        }
        normalized.push(check);
    }
    let has_automated_failure = fail_count > 0;
    let summary = format!(
        "FULL ACCEPTANCE {} | pass={} fail={} info={} manual={}",
        if has_automated_failure {
            "AUTO FAIL"
        } else {
            "AUTO PASS"
        },
        pass_count,
        fail_count,
        info_count,
        manual_count
    );
    Ok(AcceptanceReportProjectionV1 {
        session_id,
        started_at,
        completed_at,
        summary,
        pass_count,
        fail_count,
        info_count,
        manual_count,
        has_automated_failure,
        checks: normalized,
    })
}

fn require_text(
    value: &str,
    error: AcceptanceReportErrorV1,
) -> Result<String, AcceptanceReportErrorV1> {
    let trimmed = value.trim();
    if trimmed.is_empty() {
        Err(error)
    } else {
        Ok(trimmed.to_owned())
    }
}

fn bounded_evidence(value: Option<&str>) -> String {
    let normalized = value
        .unwrap_or("")
        .chars()
        .map(|character| {
            if matches!(character, '\n' | '\r') {
                ' '
            } else {
                character
            }
        })
        .collect::<String>();
    if normalized.encode_utf16().count() <= EVIDENCE_DISPLAY_LIMIT {
        return normalized;
    }
    let mut truncated = String::new();
    let mut units = 0_usize;
    for character in normalized.chars() {
        let width = character.len_utf16();
        let Some(next_units) = units.checked_add(width) else {
            break;
        };
        if next_units > EVIDENCE_TRUNCATED_LIMIT {
            break;
        }
        truncated.push(character);
        units = next_units;
    }
    truncated.push_str("...");
    truncated
}

#[cfg(test)]
mod tests {
    use super::{
        normalize_acceptance_check, project_acceptance_report, AcceptanceCheckInputV1,
        AcceptanceCheckStatusV1, AcceptanceReportErrorV1,
    };

    #[test]
    fn normalizes_check_text_and_bounds_evidence() {
        let check = normalize_acceptance_check(&AcceptanceCheckInputV1 {
            category: "  runtime  ".to_owned(),
            name: "  authority ".to_owned(),
            status: AcceptanceCheckStatusV1::Fail,
            evidence: Some(format!("a\n{}", "b".repeat(400))),
        })
        .expect("normalized");
        assert_eq!(check.category, "runtime");
        assert_eq!(check.name, "authority");
        assert_eq!(check.evidence.encode_utf16().count(), 320);
        assert!(check.evidence.ends_with("..."));
        assert!(check.compact_text.starts_with("[FAIL] runtime/authority "));
    }

    #[test]
    fn projects_counts_summary_and_preserves_order() {
        let checks = vec![
            input("runtime", "first", AcceptanceCheckStatusV1::Pass, "ok"),
            input("runtime", "second", AcceptanceCheckStatusV1::Fail, "bad"),
            input("manual", "third", AcceptanceCheckStatusV1::Info, ""),
            input("manual", "fourth", AcceptanceCheckStatusV1::Manual, ""),
        ];
        let report =
            project_acceptance_report("session-a", "t0", "t1", &checks).expect("projection");
        assert_eq!(
            report.summary,
            "FULL ACCEPTANCE AUTO FAIL | pass=1 fail=1 info=1 manual=1"
        );
        assert!(report.has_automated_failure);
        assert_eq!(report.checks[0].name, "first");
        assert_eq!(report.checks[3].status, AcceptanceCheckStatusV1::Manual);
    }

    #[test]
    fn manual_items_do_not_fail_automated_acceptance() {
        let report = project_acceptance_report(
            "session-a",
            "t0",
            "t1",
            &[input(
                "manual",
                "review",
                AcceptanceCheckStatusV1::Manual,
                "",
            )],
        )
        .expect("projection");
        assert_eq!(
            report.summary,
            "FULL ACCEPTANCE AUTO PASS | pass=0 fail=0 info=0 manual=1"
        );
        assert!(!report.has_automated_failure);
    }

    #[test]
    fn blank_identity_fields_fail_closed() {
        let check = AcceptanceCheckInputV1 {
            category: " ".to_owned(),
            name: "x".to_owned(),
            status: AcceptanceCheckStatusV1::Info,
            evidence: None,
        };
        assert_eq!(
            project_acceptance_report("session", "t0", "t1", &[check]),
            Err(AcceptanceReportErrorV1::InvalidCategory)
        );
        assert_eq!(
            project_acceptance_report(" ", "t0", "t1", &[]),
            Err(AcceptanceReportErrorV1::InvalidSessionId)
        );
        assert_eq!(
            project_acceptance_report("session", "", "t1", &[]),
            Err(AcceptanceReportErrorV1::InvalidTimestamp)
        );
    }

    fn input(
        category: &str,
        name: &str,
        status: AcceptanceCheckStatusV1,
        evidence: &str,
    ) -> AcceptanceCheckInputV1 {
        AcceptanceCheckInputV1 {
            category: category.to_owned(),
            name: name.to_owned(),
            status,
            evidence: Some(evidence.to_owned()),
        }
    }
}
