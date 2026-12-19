//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/diagnostics.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   在解析阶段收集缺项、冲突和拒绝原因，并在裁剪为预览前保持稳定分类。
//!
//! 边界与不变量：
//!   只记录诊断，不修复输入；同一失败路径只表达已观察事实。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use crate::model::{LegacyFinding, LegacyIssueCode};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum FindingCategory {
    Missing,
    Conflict,
    Rejection,
    OutOfScope,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct ParserIssue {
    pub category: FindingCategory,
    pub finding: LegacyFinding,
}

impl ParserIssue {
    pub(crate) fn missing(
        code: LegacyIssueCode,
        path: impl Into<String>,
        message: impl Into<String>,
    ) -> Self {
        Self {
            category: FindingCategory::Missing,
            finding: LegacyFinding::new(code, path, message),
        }
    }

    pub(crate) fn conflict(
        code: LegacyIssueCode,
        path: impl Into<String>,
        message: impl Into<String>,
    ) -> Self {
        Self {
            category: FindingCategory::Conflict,
            finding: LegacyFinding::new(code, path, message),
        }
    }

    pub(crate) fn rejection(
        code: LegacyIssueCode,
        path: impl Into<String>,
        message: impl Into<String>,
    ) -> Self {
        Self {
            category: FindingCategory::Rejection,
            finding: LegacyFinding::new(code, path, message),
        }
    }

    pub(crate) fn out_of_scope(path: impl Into<String>, message: impl Into<String>) -> Self {
        Self {
            category: FindingCategory::OutOfScope,
            finding: LegacyFinding::new(LegacyIssueCode::OutOfScope, path, message),
        }
    }

    pub(crate) fn with_code_evidence(
        mut self,
        evidence: impl IntoIterator<Item = impl Into<String>>,
    ) -> Self {
        self.finding = self.finding.with_code_evidence(evidence);
        self
    }
}

#[derive(Clone, Debug, Default)]
pub(crate) struct Diagnostics {
    missing: Vec<LegacyFinding>,
    conflicts: Vec<LegacyFinding>,
    rejections: Vec<LegacyFinding>,
    out_of_scope: Vec<LegacyFinding>,
}

impl Diagnostics {
    pub(crate) fn push(&mut self, issue: ParserIssue) {
        let destination = match issue.category {
            FindingCategory::Missing => &mut self.missing,
            FindingCategory::Conflict => &mut self.conflicts,
            FindingCategory::Rejection => &mut self.rejections,
            FindingCategory::OutOfScope => &mut self.out_of_scope,
        };
        if !destination.contains(&issue.finding) {
            destination.push(issue.finding);
        }
    }

    pub(crate) fn extend(&mut self, issues: impl IntoIterator<Item = ParserIssue>) {
        for issue in issues {
            self.push(issue);
        }
    }

    pub(crate) fn into_parts(
        self,
    ) -> (
        Vec<LegacyFinding>,
        Vec<LegacyFinding>,
        Vec<LegacyFinding>,
        Vec<LegacyFinding>,
    ) {
        (
            self.missing,
            self.conflicts,
            self.rejections,
            self.out_of_scope,
        )
    }
}
