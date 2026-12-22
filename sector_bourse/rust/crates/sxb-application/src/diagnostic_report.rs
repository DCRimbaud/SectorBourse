//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/diagnostic_report.rs
//! Crate：sxb-application
//!
//! 职责：
//!   提供玩家只读诊断命令的规范化解析、稳定用法文本、单 key 持久化摘要报告，以及
//!   紧凑失败诊断的有限类型链归类、指纹和输出编码。
//!
//! 边界与不变量：
//!   不读取游戏对象、JNI、文件、存档或异常消息；只消费值型输入。命令规则只识别
//!   `sxb check`、`sxb dump`、`sxb recover inspect`、`sxb recover export` 和 `sxb help`。
//!   紧凑失败摘要不访问异常本地化文本或堆栈，未知类型按键值哈希归并，输出规则保持
//!   既有逐字符行为与稳定指纹。
//!
//! 失败语义：
//!   未知命令返回稳定语法拒绝或期望前缀拒绝；空的失败类型链、空类型名和越界循环起点
//!   显式拒绝，不生成半份编码。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

const COMPACT_CODE_FALLBACK: &str = "SXB-UNKNOWN";
const COMPACT_CONTEXT_FALLBACK: &str = "na";
const COMPACT_CODE_LIMIT_CHARS: usize = 36;
const COMPACT_CONTEXT_LIMIT_CHARS: usize = 22;
const COMPACT_MAX_CAUSE_DEPTH: usize = 4;
const REPORT_SCHEMA_VERSION: u32 = 1;
const COMMAND_PARSE_DIAGNOSTIC: &str = "SXB-DIAGNOSTIC-COMMAND";

/// 可由玩家只读诊断入口执行的稳定命令。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DiagnosticCommandV1 {
    /// 返回当前运行时持久化状态摘要。
    Check,
    /// 执行与检查相同的只读报告生成；宿主是否落盘由调用边界决定。
    Dump,
    /// 读取恢复检查摘要。
    RecoverInspect,
    /// 生成恢复导出报告；宿主是否落盘由调用边界决定。
    RecoverExport,
    /// 返回固定命令用法文本。
    Help,
}

impl DiagnosticCommandV1 {
    /// 解析一条忽略首尾低码位空白且不区分 ASCII 指令大小写的诊断命令。
    pub fn parse(command_line: &str) -> Result<Self, DiagnosticCommandParseErrorV1> {
        let trimmed = command_line.trim_matches(|character: char| character <= '\u{20}');
        let normalized = trimmed.to_lowercase();
        let args = normalized
            .split(|character: char| {
                matches!(character, ' ' | '\t' | '\n' | '\u{0b}' | '\u{0c}' | '\r')
            })
            .filter(|part| !part.is_empty())
            .collect::<Vec<_>>();
        if args.len() < 2 || args.first().copied() != Some("sxb") {
            return Err(DiagnosticCommandParseErrorV1::ExpectedPrefix);
        }
        match args.as_slice() {
            ["sxb", "check"] => Ok(Self::Check),
            ["sxb", "dump"] => Ok(Self::Dump),
            ["sxb", "recover", "inspect"] => Ok(Self::RecoverInspect),
            ["sxb", "recover", "export"] => Ok(Self::RecoverExport),
            ["sxb", "help"] => Ok(Self::Help),
            _ => Err(DiagnosticCommandParseErrorV1::UnsupportedCommand),
        }
    }

    /// 返回报告使用的稳定短命令标识。
    #[must_use]
    pub const fn id(self) -> &'static str {
        match self {
            Self::Check => "check",
            Self::Dump => "dump",
            Self::RecoverInspect => "recover-inspect",
            Self::RecoverExport => "recover-export",
            Self::Help => "help",
        }
    }

    /// 返回跨语言协议使用的稳定枚举名。
    #[must_use]
    pub const fn wire_name(self) -> &'static str {
        match self {
            Self::Check => "CHECK",
            Self::Dump => "DUMP",
            Self::RecoverInspect => "RECOVER_INSPECT",
            Self::RecoverExport => "RECOVER_EXPORT",
            Self::Help => "HELP",
        }
    }

    /// 从协议枚举名恢复命令；未知名称返回 `None`。
    #[must_use]
    pub fn from_wire_name(value: &str) -> Option<Self> {
        match value {
            "CHECK" => Some(Self::Check),
            "DUMP" => Some(Self::Dump),
            "RECOVER_INSPECT" => Some(Self::RecoverInspect),
            "RECOVER_EXPORT" => Some(Self::RecoverExport),
            "HELP" => Some(Self::Help),
            _ => None,
        }
    }

    /// 返回所有支持命令的固定单行帮助文本。
    #[must_use]
    pub const fn usage() -> &'static str {
        "sxb check | sxb dump | sxb recover inspect | sxb recover export | sxb help"
    }
}

/// 命令文本无法被规范化解析时的稳定原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DiagnosticCommandParseErrorV1 {
    /// 缺少命令主体、命令前缀不是 `sxb`，或参数数量不足。
    ExpectedPrefix,
    /// 前缀和参数数量可见，但命令或子命令不在白名单内。
    UnsupportedCommand,
}

impl DiagnosticCommandParseErrorV1 {
    /// 返回诊断解析拒绝的稳定错误码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        COMMAND_PARSE_DIAGNOSTIC
    }

    /// 返回调用方可直接呈现的稳定错误文本。
    #[must_use]
    pub fn message(self, command_line: &str) -> String {
        match self {
            Self::ExpectedPrefix => "expected a command beginning with sxb".to_owned(),
            Self::UnsupportedCommand => {
                format!("unsupported sxb diagnostic command: {command_line}")
            }
        }
    }
}

/// 持久化摘要中的最近保存回调事件。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DiagnosticSaveEventV1 {
    /// 当前会话尚未观察到保存回调。
    NotObserved,
    /// 引擎已进入保存前回调。
    BeforeSave,
    /// 引擎已报告保存后回调；持久化提交仍未确认。
    AfterSaveCallback,
    /// 引擎报告保存失败。
    SaveFailed,
}

impl DiagnosticSaveEventV1 {
    /// 从稳定协议枚举名解析保存事件。
    #[must_use]
    pub fn from_wire_name(value: &str) -> Option<Self> {
        match value {
            "NOT_OBSERVED" => Some(Self::NotObserved),
            "BEFORE_SAVE" => Some(Self::BeforeSave),
            "AFTER_SAVE_CALLBACK" => Some(Self::AfterSaveCallback),
            "SAVE_FAILED" => Some(Self::SaveFailed),
            _ => None,
        }
    }

    /// 返回保存事件的协议枚举名。
    #[must_use]
    pub const fn wire_name(self) -> &'static str {
        match self {
            Self::NotObserved => "NOT_OBSERVED",
            Self::BeforeSave => "BEFORE_SAVE",
            Self::AfterSaveCallback => "AFTER_SAVE_CALLBACK",
            Self::SaveFailed => "SAVE_FAILED",
        }
    }
}

/// 单 key 持久化摘要的原始只读字段。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DiagnosticPersistenceStatusV1<'a> {
    /// 当前运行时是否绑定了单 key 持久化。
    pub bound: bool,
    /// 当前是否允许执行保存动作。
    pub write_allowed: bool,
    /// 最近观察到的引擎保存回调事件。
    pub save_event: DiagnosticSaveEventV1,
    /// 绑定时可空的状态诊断码。
    pub diagnostic_code: Option<&'a str>,
}

/// 生成只包含当前持久化摘要的稳定行式诊断报告。
#[must_use]
pub fn render_diagnostic_report(
    command: DiagnosticCommandV1,
    persistence: Option<&DiagnosticPersistenceStatusV1<'_>>,
) -> String {
    let mut report = format!(
        "schema_version={REPORT_SCHEMA_VERSION}\ncommand={}\n",
        command.id()
    );
    let Some(persistence) = persistence else {
        report.push_str("persistence_status=UNAVAILABLE\n");
        return report;
    };
    report.push_str(if persistence.bound {
        "persistence_status=ACTIVE\n"
    } else {
        "persistence_status=UNAVAILABLE\n"
    });
    report.push_str(&format!(
        "persistence_bound={}\npersistence_write_allowed={}\n",
        persistence.bound, persistence.write_allowed
    ));
    report.push_str(&format!(
        "persistence_save_event={}\npersistence_diagnostic={}\n",
        persistence.save_event.wire_name(),
        persistence.diagnostic_code.unwrap_or("")
    ));
    report
}

/// 异常类型链的稳定名称输入；名称只来自宿主的异常类型，不包含消息或堆栈。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct FailureTypeChainV1<'a> {
    /// 从最外层异常开始按 cause 链接排列的类型名。
    pub types: &'a [String],
    /// 多节点循环 cause 链回到链内节点时的起始下标；自循环不产生循环起点。
    pub cycle_start: Option<usize>,
}

/// 紧凑失败诊断的稳定输出与去重指纹。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompactFailureDiagnosticTextV1 {
    /// 单行预编码诊断文本。
    pub text: String,
    /// 对编码文本 UTF-16 码元序列计算得到的 8 位小写十六进制指纹。
    pub fingerprint: String,
}

/// 异常类型链输入不符合可编码形状。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompactFailureChainErrorV1 {
    /// 异常类型链为空或包含空类型名。
    InvalidTypes,
    /// 循环起点不在已提供的类型链范围内。
    InvalidCycleStart,
}

/// 生成紧凑失败诊断文本及其稳定去重指纹。
pub fn render_compact_failure_diagnostic(
    code: Option<&str>,
    context: Option<&str>,
    failure: Option<&FailureTypeChainV1<'_>>,
) -> Result<CompactFailureDiagnosticTextV1, CompactFailureChainErrorV1> {
    let mut text = String::from("SXB1|E=");
    text.push_str(&normalized_token(
        code,
        COMPACT_CODE_FALLBACK,
        COMPACT_CODE_LIMIT_CHARS,
    ));
    text.push_str("|C=");
    text.push_str(&normalized_token(
        context,
        COMPACT_CONTEXT_FALLBACK,
        COMPACT_CONTEXT_LIMIT_CHARS,
    ));
    let Some(chain) = failure else {
        text.push_str("|X=0");
        return Ok(compact_result(text));
    };
    if chain.types.is_empty() || chain.types.iter().any(String::is_empty) {
        return Err(CompactFailureChainErrorV1::InvalidTypes);
    }
    if let Some(cycle_start) = chain.cycle_start {
        if cycle_start >= chain.types.len() {
            return Err(CompactFailureChainErrorV1::InvalidCycleStart);
        }
    }
    let first = chain
        .types
        .first()
        .ok_or(CompactFailureChainErrorV1::InvalidTypes)?;
    text.push_str("|X=");
    text.push_str(&exception_code(first));
    let mut depth = 0usize;
    for position in 1..=COMPACT_MAX_CAUSE_DEPTH {
        let Some(name) = chain_type_at(chain, position) else {
            break;
        };
        text.push('>');
        text.push_str(&exception_code(name));
        depth = depth.saturating_add(1);
    }
    text.push_str(&format!("|D={depth}"));
    Ok(compact_result(text))
}

fn compact_result(text: String) -> CompactFailureDiagnosticTextV1 {
    let mut hash = 0xcbf2_9ce4_8422_2325_u64;
    for unit in text.encode_utf16() {
        hash ^= u64::from(unit);
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
    }
    let fingerprint = format!("{:08x}", hash & 0xffff_ffff);
    CompactFailureDiagnosticTextV1 { text, fingerprint }
}

fn chain_type_at<'a>(chain: &'a FailureTypeChainV1<'a>, position: usize) -> Option<&'a str> {
    if let Some(value) = chain.types.get(position) {
        return Some(value.as_str());
    }
    let cycle_start = chain.cycle_start?;
    let cycle_length = chain.types.len().checked_sub(cycle_start)?;
    if cycle_length == 0 {
        return None;
    }
    let offset = position
        .checked_sub(cycle_start)?
        .checked_rem(cycle_length)?;
    chain
        .types
        .get(cycle_start.checked_add(offset)?)
        .map(String::as_str)
}

fn normalized_token(value: Option<&str>, fallback: &str, maximum: usize) -> String {
    let Some(value) = value else {
        return fallback.to_owned();
    };
    if value.is_empty() {
        return fallback.to_owned();
    }
    let mut result = String::new();
    let mut separator = false;
    for unit in value.encode_utf16() {
        if result.chars().count() >= maximum {
            break;
        }
        if is_java_letter_or_digit(unit) || unit == u16::from(b'.') || unit == u16::from(b'-') {
            if let Some(character) = uppercase_single_unit(unit) {
                result.push(character);
            }
            separator = false;
        } else if !separator && !result.is_empty() {
            result.push('-');
            separator = true;
        }
    }
    while result.ends_with('-') {
        result.pop();
    }
    if result.is_empty() {
        fallback.to_owned()
    } else {
        result
    }
}

fn uppercase_single_unit(unit: u16) -> Option<char> {
    let character = char::from_u32(u32::from(unit))?;
    let mut uppercase = character.to_uppercase();
    let first = uppercase.next()?;
    if uppercase.next().is_some() {
        return Some(character);
    }
    Some(first)
}

fn is_java_letter_or_digit(unit: u16) -> bool {
    char::from_u32(u32::from(unit))
        .map(|character| character.is_alphanumeric())
        .unwrap_or(false)
}

fn exception_code(name: &str) -> String {
    if name.ends_with("SecurityException") {
        return "SE".to_owned();
    }
    if name.ends_with("IllegalStateException") {
        return "ISE".to_owned();
    }
    if name.ends_with("IllegalArgumentException") {
        return "IAE".to_owned();
    }
    if name.ends_with("NullPointerException") {
        return "NPE".to_owned();
    }
    if name.ends_with("IOException") {
        return "IOE".to_owned();
    }
    if name.ends_with("LinkageError") {
        return "LE".to_owned();
    }
    if name.ends_with("OutOfMemoryError") {
        return "OOM".to_owned();
    }
    if name.ends_with("RuntimeException") {
        return "RE".to_owned();
    }
    if name.ends_with("Exception") {
        return "EX".to_owned();
    }
    if name.ends_with("Error") {
        return "ER".to_owned();
    }
    let mut hash: i32 = 0;
    for unit in name.encode_utf16() {
        hash = hash.wrapping_mul(31).wrapping_add(i32::from(unit));
    }
    format!("U{:04x}", (hash as u32) & 0xffff)
}

#[cfg(test)]
mod tests {
    use super::{
        render_compact_failure_diagnostic, render_diagnostic_report, DiagnosticCommandParseErrorV1,
        DiagnosticCommandV1, DiagnosticPersistenceStatusV1, DiagnosticSaveEventV1,
        FailureTypeChainV1,
    };

    #[test]
    fn parses_supported_commands_and_normalizes_only_case_and_low_whitespace() {
        assert_eq!(
            DiagnosticCommandV1::parse("sxb check"),
            Ok(DiagnosticCommandV1::Check)
        );
        assert_eq!(
            DiagnosticCommandV1::parse(" \u{20}SXB\tDuMp\r\n"),
            Ok(DiagnosticCommandV1::Dump)
        );
        assert_eq!(
            DiagnosticCommandV1::parse("sxb recover inspect"),
            Ok(DiagnosticCommandV1::RecoverInspect)
        );
        assert_eq!(
            DiagnosticCommandV1::parse("sxb recover export"),
            Ok(DiagnosticCommandV1::RecoverExport)
        );
        assert_eq!(
            DiagnosticCommandV1::parse("sxb help"),
            Ok(DiagnosticCommandV1::Help)
        );
    }

    #[test]
    fn command_rejections_preserve_exact_messages_and_usage() {
        assert_eq!(
            DiagnosticCommandV1::parse(""),
            Err(DiagnosticCommandParseErrorV1::ExpectedPrefix)
        );
        assert_eq!(
            DiagnosticCommandV1::parse("sxb"),
            Err(DiagnosticCommandParseErrorV1::ExpectedPrefix)
        );
        assert_eq!(
            DiagnosticCommandV1::parse("check"),
            Err(DiagnosticCommandParseErrorV1::ExpectedPrefix)
        );
        assert_eq!(
            DiagnosticCommandParseErrorV1::ExpectedPrefix.message("check"),
            "expected a command beginning with sxb"
        );
        assert_eq!(
            DiagnosticCommandV1::parse("sxb check extra"),
            Err(DiagnosticCommandParseErrorV1::UnsupportedCommand)
        );
        assert_eq!(
            DiagnosticCommandParseErrorV1::UnsupportedCommand.message("sxb check extra"),
            "unsupported sxb diagnostic command: sxb check extra"
        );
        assert_eq!(
            DiagnosticCommandV1::usage(),
            "sxb check | sxb dump | sxb recover inspect | sxb recover export | sxb help"
        );
        assert_eq!(DiagnosticCommandV1::RecoverInspect.id(), "recover-inspect");
        assert_eq!(
            DiagnosticCommandV1::RecoverExport.wire_name(),
            "RECOVER_EXPORT"
        );
    }

    #[test]
    fn report_matches_all_persistence_states_byte_for_byte() {
        assert_eq!(
            render_diagnostic_report(DiagnosticCommandV1::Check, None),
            "schema_version=1\ncommand=check\npersistence_status=UNAVAILABLE\n"
        );
        let active = DiagnosticPersistenceStatusV1 {
            bound: true,
            write_allowed: true,
            save_event: DiagnosticSaveEventV1::NotObserved,
            diagnostic_code: None,
        };
        assert_eq!(
            render_diagnostic_report(DiagnosticCommandV1::Dump, Some(&active)),
            concat!(
                "schema_version=1\n",
                "command=dump\n",
                "persistence_status=ACTIVE\n",
                "persistence_bound=true\n",
                "persistence_write_allowed=true\n",
                "persistence_save_event=NOT_OBSERVED\n",
                "persistence_diagnostic=\n"
            )
        );
        let unavailable = DiagnosticPersistenceStatusV1 {
            bound: false,
            write_allowed: false,
            save_event: DiagnosticSaveEventV1::NotObserved,
            diagnostic_code: Some("SXB-SAVE-MAP-ACCESS"),
        };
        assert_eq!(
            render_diagnostic_report(DiagnosticCommandV1::RecoverInspect, Some(&unavailable)),
            concat!(
                "schema_version=1\n",
                "command=recover-inspect\n",
                "persistence_status=UNAVAILABLE\n",
                "persistence_bound=false\n",
                "persistence_write_allowed=false\n",
                "persistence_save_event=NOT_OBSERVED\n",
                "persistence_diagnostic=SXB-SAVE-MAP-ACCESS\n"
            )
        );
        let failed = DiagnosticPersistenceStatusV1 {
            bound: true,
            write_allowed: false,
            save_event: DiagnosticSaveEventV1::SaveFailed,
            diagnostic_code: None,
        };
        assert_eq!(
            render_diagnostic_report(DiagnosticCommandV1::RecoverExport, Some(&failed)),
            concat!(
                "schema_version=1\n",
                "command=recover-export\n",
                "persistence_status=ACTIVE\n",
                "persistence_bound=true\n",
                "persistence_write_allowed=false\n",
                "persistence_save_event=SAVE_FAILED\n",
                "persistence_diagnostic=\n"
            )
        );
    }

    #[test]
    fn compact_failure_matches_frozen_golden_vectors() {
        let null_failure =
            render_compact_failure_diagnostic(Some("sxb save runtime"), Some("before save"), None)
                .expect("null failure");
        assert_eq!(
            null_failure.text,
            "SXB1|E=SXB-SAVE-RUNTIME|C=BEFORE-SAVE|X=0"
        );
        assert_eq!(null_failure.fingerprint, "a278ba23");

        let nested_types = vec![
            "java.lang.IllegalStateException".to_owned(),
            "java.lang.SecurityException".to_owned(),
        ];
        let nested = FailureTypeChainV1 {
            types: &nested_types,
            cycle_start: None,
        };
        let nested = render_compact_failure_diagnostic(
            Some("sxb save runtime"),
            Some("before save"),
            Some(&nested),
        )
        .expect("nested failure");
        assert_eq!(
            nested.text,
            "SXB1|E=SXB-SAVE-RUNTIME|C=BEFORE-SAVE|X=ISE>SE|D=1"
        );
        assert_eq!(nested.fingerprint, "b4e91fd0");

        let long = render_compact_failure_diagnostic(
            Some("SXB-LONG"),
            Some(&"x".repeat(20_000)),
            Some(&FailureTypeChainV1 {
                types: &["java.lang.RuntimeException".to_owned()],
                cycle_start: None,
            }),
        )
        .expect("long context");
        assert_eq!(
            long.text,
            "SXB1|E=SXB-LONG|C=XXXXXXXXXXXXXXXXXXXXXX|X=RE|D=0"
        );
        assert_eq!(long.fingerprint, "14eb0e3c");

        let unknown_types = vec![
            "java.lang.Throwable".to_owned(),
            "java.lang.Throwable".to_owned(),
        ];
        let unknown = render_compact_failure_diagnostic(
            None,
            Some(""),
            Some(&FailureTypeChainV1 {
                types: &unknown_types,
                cycle_start: None,
            }),
        )
        .expect("unknown types");
        assert_eq!(unknown.text, "SXB1|E=SXB-UNKNOWN|C=na|X=Uf26c>Uf26c|D=1");
        assert_eq!(unknown.fingerprint, "6816506f");
    }

    #[test]
    fn compact_failure_preserves_unicode_separators_cycles_and_documented_length() {
        let unicode =
            render_compact_failure_diagnostic(Some("sxb-ßeta-東京"), Some("a\tb\nc"), None)
                .expect("unicode");
        assert_eq!(unicode.text, "SXB1|E=SXB-ßETA-東京|C=A-B-C|X=0");
        assert_eq!(unicode.fingerprint, "e47d4469");

        let punctuation = render_compact_failure_diagnostic(
            Some("  sxb save!!runtime  "),
            Some(" before__save "),
            None,
        )
        .expect("punctuation");
        assert_eq!(
            punctuation.text,
            "SXB1|E=SXB-SAVE-RUNTIME|C=BEFORE-SAVE|X=0"
        );
        let fallback =
            render_compact_failure_diagnostic(Some("!!!"), Some("  "), None).expect("fallback");
        assert_eq!(fallback.text, "SXB1|E=SXB-UNKNOWN|C=na|X=0");

        let cycle_types = vec![
            "java.lang.Throwable".to_owned(),
            "java.lang.RuntimeException".to_owned(),
        ];
        let cycle = render_compact_failure_diagnostic(
            Some("CYCLE"),
            Some("loop"),
            Some(&FailureTypeChainV1 {
                types: &cycle_types,
                cycle_start: Some(0),
            }),
        )
        .expect("cycle");
        assert_eq!(
            cycle.text,
            "SXB1|E=CYCLE|C=LOOP|X=Uf26c>RE>Uf26c>RE>Uf26c|D=4"
        );
        assert_eq!(cycle.fingerprint, "33518165");

        let maximum_types = vec!["java.lang.Throwable".to_owned(); 5];
        let maximum = render_compact_failure_diagnostic(
            Some("012345678901234567890123456789012345"),
            Some("abcdefghijklmnopqrstuvwxyz"),
            Some(&FailureTypeChainV1 {
                types: &maximum_types,
                cycle_start: None,
            }),
        )
        .expect("maximum");
        assert_eq!(
            maximum.text,
            "SXB1|E=012345678901234567890123456789012345|C=ABCDEFGHIJKLMNOPQRSTUV|X=Uf26c>Uf26c>Uf26c>Uf26c>Uf26c|D=4"
        );
        assert_eq!(maximum.text.chars().count(), 104);
        assert_eq!(maximum.fingerprint, "98228f66");
    }

    #[test]
    fn compact_failure_rejects_malformed_type_chains() {
        let empty = render_compact_failure_diagnostic(
            None,
            None,
            Some(&FailureTypeChainV1 {
                types: &[],
                cycle_start: None,
            }),
        );
        assert_eq!(empty, Err(super::CompactFailureChainErrorV1::InvalidTypes));
        let empty_name = vec![String::new()];
        assert_eq!(
            render_compact_failure_diagnostic(
                None,
                None,
                Some(&FailureTypeChainV1 {
                    types: &empty_name,
                    cycle_start: None,
                }),
            ),
            Err(super::CompactFailureChainErrorV1::InvalidTypes)
        );
        let one = vec!["java.lang.RuntimeException".to_owned()];
        assert_eq!(
            render_compact_failure_diagnostic(
                None,
                None,
                Some(&FailureTypeChainV1 {
                    types: &one,
                    cycle_start: Some(1),
                }),
            ),
            Err(super::CompactFailureChainErrorV1::InvalidCycleStart)
        );
    }
}
