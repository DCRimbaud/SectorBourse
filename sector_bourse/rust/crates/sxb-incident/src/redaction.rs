//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/src/redaction.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   提供诊断专用脱敏文本、安全机器标识，以及明确禁止复制正式存档的策略类型。
//!
//! 边界与不变量：
//!   拒绝控制字符、双向控制和零宽格式字符；敏感赋值与用户目录路径在写入模型前遮蔽；
//!   文本和标识超长时拒绝而不是截断，正式存档复制策略只有 `Excluded` 一个可编码值。
//!
//! 失败语义：
//!   原始或已编码文本若仍会触发脱敏规则、包含控制字符或越界，立即返回稳定错误。
//!
//! 已知风险：
//!   脱敏是诊断字段的保守兜底，不替代调用方禁止传入正式存档、密码或第三方私有载荷。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::IncidentCodecError;

/// 单个诊断文本字段允许的最大 UTF-8 字节数。
pub const MAX_TEXT_BYTES: usize = 2048;
/// 诊断动作环允许的最大容量。
pub const MAX_ACTION_RING_CAPACITY: u32 = 4096;
/// 诊断动作环建议的默认容量。
pub const DEFAULT_ACTION_RING_CAPACITY: u32 = 256;

pub(crate) const MAX_IDENTIFIER_BYTES: usize = 128;
const REDACTION_MARKER: &str = "[REDACTED]";
const USERPROFILE_MARKER: &str = "%USERPROFILE%";
const HOME_MARKER: &str = "$HOME";

// 键名先忽略大小写并移除下划线、连字符和点后比较，使 snake_case、camelCase 与 header 形式
// 使用同一份白名单；列表只保存归一化后的 ASCII 字符。
const SENSITIVE_KEYS: &[&str] = &[
    "authorization",
    "proxyauthorization",
    "password",
    "passwd",
    "secret",
    "token",
    "accesstoken",
    "refreshtoken",
    "idtoken",
    "authtoken",
    "sessiontoken",
    "bearertoken",
    "apikey",
    "xapikey",
    "cookie",
    "setcookie",
    "privatekey",
    "secretkey",
    "accesskey",
    "accesskeyid",
    "credential",
    "credentials",
    "sessionkey",
    "clientsecret",
    "savepath",
    "savespath",
    "campaignpath",
    "playerpath",
    "playername",
    "username",
    "formalsave",
    "savepayload",
    "savedata",
    "savecontent",
    "persistentdata",
    "sectorboursesave",
];

/// 已按诊断策略脱敏且通过控制字符检查的文本。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct RedactedText(String);

impl RedactedText {
    /// 从不可信诊断文本构造值，先遮蔽敏感赋值和用户目录，再检查长度与限制。
    pub fn from_untrusted(raw: &str) -> Result<Self, IncidentCodecError> {
        validate_common_text(raw, "text")?;
        let redacted = redact_text(raw, "text")?;
        validate_common_text(&redacted, "text")?;
        Ok(Self(redacted))
    }

    pub(crate) fn from_canonical(
        raw: String,
        field: &'static str,
    ) -> Result<Self, IncidentCodecError> {
        validate_common_text(&raw, field)?;
        let redacted = redact_text(&raw, field)?;
        if redacted != raw {
            return Err(IncidentCodecError::UnredactedSensitiveContent { field });
        }
        Ok(Self(raw))
    }

    pub(crate) fn validate_canonical(&self, field: &'static str) -> Result<(), IncidentCodecError> {
        validate_common_text(&self.0, field)?;
        let redacted = redact_text(&self.0, field)?;
        if redacted != self.0 {
            return Err(IncidentCodecError::UnredactedSensitiveContent { field });
        }
        Ok(())
    }

    /// 返回已脱敏文本。
    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl AsRef<str> for RedactedText {
    fn as_ref(&self) -> &str {
        self.as_str()
    }
}

/// 允许出现在机器标识字段中的受限 ASCII 标识。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct SafeIdentifier(String);

impl SafeIdentifier {
    /// 构造并校验诊断机器标识。
    pub fn new(value: impl Into<String>) -> Result<Self, IncidentCodecError> {
        Self::from_canonical_field(value.into(), "identifier")
    }

    pub(crate) fn from_canonical(
        value: String,
        field: &'static str,
    ) -> Result<Self, IncidentCodecError> {
        Self::from_canonical_field(value, field)
    }

    pub(crate) fn validate_canonical(&self, field: &'static str) -> Result<(), IncidentCodecError> {
        validate_identifier(&self.0, field)
    }

    /// 返回标识文本。
    #[must_use]
    pub fn as_str(&self) -> &str {
        &self.0
    }

    fn from_canonical_field(
        value: String,
        field: &'static str,
    ) -> Result<Self, IncidentCodecError> {
        validate_identifier(&value, field)?;
        Ok(Self(value))
    }
}

impl AsRef<str> for SafeIdentifier {
    fn as_ref(&self) -> &str {
        self.as_str()
    }
}

/// 正式存档内容策略；v1 只允许明确排除。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
pub enum FormalSaveContentPolicy {
    /// 禁止把正式存档或其中的私有载荷复制进诊断包。
    Excluded = 1,
}

impl FormalSaveContentPolicy {
    pub(crate) fn from_code(value: u8) -> Result<Self, IncidentCodecError> {
        match value {
            1 => Ok(Self::Excluded),
            _ => Err(IncidentCodecError::FormalSaveCopyForbidden),
        }
    }

    pub(crate) const fn code(self) -> u8 {
        self as u8
    }
}

/// 写入必选环境 section 的脱敏策略声明。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct RedactionContext {
    policy_version: u16,
    formal_save_content: FormalSaveContentPolicy,
}

impl RedactionContext {
    /// 当前脱敏策略版本。
    pub const POLICY_VERSION: u16 = 1;

    /// 构造固定的 v1 脱敏策略。
    #[must_use]
    pub const fn new() -> Self {
        Self {
            policy_version: Self::POLICY_VERSION,
            formal_save_content: FormalSaveContentPolicy::Excluded,
        }
    }

    /// 返回策略版本。
    #[must_use]
    pub const fn policy_version(self) -> u16 {
        self.policy_version
    }

    /// 返回正式存档内容策略。
    #[must_use]
    pub const fn formal_save_content(self) -> FormalSaveContentPolicy {
        self.formal_save_content
    }

    pub(crate) fn from_canonical(
        policy_version: u16,
        formal_save_content: u8,
    ) -> Result<Self, IncidentCodecError> {
        if policy_version != Self::POLICY_VERSION {
            return Err(IncidentCodecError::UnsupportedRedactionPolicyVersion(
                policy_version,
            ));
        }
        Ok(Self {
            policy_version,
            formal_save_content: FormalSaveContentPolicy::from_code(formal_save_content)?,
        })
    }

    pub(crate) fn validate_canonical(&self) -> Result<(), IncidentCodecError> {
        if self.policy_version != Self::POLICY_VERSION {
            return Err(IncidentCodecError::UnsupportedRedactionPolicyVersion(
                self.policy_version,
            ));
        }
        if self.formal_save_content != FormalSaveContentPolicy::Excluded {
            return Err(IncidentCodecError::FormalSaveCopyForbidden);
        }
        Ok(())
    }
}

impl Default for RedactionContext {
    fn default() -> Self {
        Self::new()
    }
}

pub(crate) fn validate_common_text(
    value: &str,
    field: &'static str,
) -> Result<(), IncidentCodecError> {
    if value.is_empty() {
        return Err(IncidentCodecError::EmptyText { field });
    }
    if value.len() > MAX_TEXT_BYTES {
        return Err(IncidentCodecError::FieldTooLong {
            field,
            length: value.len(),
            maximum: MAX_TEXT_BYTES,
        });
    }
    if value.chars().any(is_forbidden_text_character) {
        return Err(IncidentCodecError::ControlCharacter { field });
    }
    Ok(())
}

fn validate_identifier(value: &str, field: &'static str) -> Result<(), IncidentCodecError> {
    if value.is_empty() {
        return Err(IncidentCodecError::EmptyText { field });
    }
    if value.len() > MAX_IDENTIFIER_BYTES {
        return Err(IncidentCodecError::FieldTooLong {
            field,
            length: value.len(),
            maximum: MAX_IDENTIFIER_BYTES,
        });
    }
    if value.chars().any(is_forbidden_text_character) {
        return Err(IncidentCodecError::ControlCharacter { field });
    }
    if !value
        .bytes()
        .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-' | b':'))
    {
        return Err(IncidentCodecError::InvalidIdentifier { field });
    }
    Ok(())
}

fn is_forbidden_text_character(character: char) -> bool {
    character.is_control()
        || matches!(
            character,
            '\u{061c}'
                | '\u{180e}'
                | '\u{200b}'..='\u{200f}'
                | '\u{202a}'..='\u{202e}'
                | '\u{2060}'..='\u{206f}'
                | '\u{feff}'
        )
}

fn redact_text(raw: &str, field: &'static str) -> Result<String, IncidentCodecError> {
    let mut output = String::with_capacity(raw.len());
    let mut cursor = 0_usize;
    while cursor < raw.len() {
        let remainder = raw
            .get(cursor..)
            .ok_or(IncidentCodecError::InvalidUtf8 { field })?;

        if let Some((value_start, value_end)) = sensitive_assignment(raw, cursor) {
            let prefix = raw
                .get(cursor..value_start)
                .ok_or(IncidentCodecError::InvalidUtf8 { field })?;
            output.push_str(prefix);
            output.push_str(REDACTION_MARKER);
            cursor = value_end;
            continue;
        }

        if let Some((replacement, end)) = user_path(raw, cursor) {
            output.push_str(replacement);
            cursor = end;
            continue;
        }

        let character = remainder
            .chars()
            .next()
            .ok_or(IncidentCodecError::InvalidUtf8 { field })?;
        output.push(character);
        cursor = cursor
            .checked_add(character.len_utf8())
            .ok_or(IncidentCodecError::CounterOverflow)?;
    }
    if output.len() > MAX_TEXT_BYTES {
        return Err(IncidentCodecError::FieldTooLong {
            field,
            length: output.len(),
            maximum: MAX_TEXT_BYTES,
        });
    }
    Ok(output)
}

fn sensitive_assignment(full: &str, cursor: usize) -> Option<(usize, usize)> {
    if !is_word_boundary(full, cursor) {
        return None;
    }
    let bytes = full.as_bytes();
    let mut key_end = cursor;
    while let Some(byte) = bytes.get(key_end) {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'-' | b'.') {
            key_end = key_end.checked_add(1)?;
        } else {
            break;
        }
    }
    if key_end == cursor {
        return None;
    }
    let after_key = skip_spaces(bytes, key_end)?;
    let separator = *bytes.get(after_key)?;
    if !matches!(separator, b'=' | b':') {
        return None;
    }
    let key = full.get(cursor..key_end)?;
    if !is_sensitive_key(key) {
        return None;
    }
    let value_start = skip_spaces(bytes, after_key.checked_add(1)?)?;
    let value_end = assignment_value_end(bytes, value_start)?;
    Some((value_start, value_end))
}

fn is_sensitive_key(value: &str) -> bool {
    SENSITIVE_KEYS.iter().any(|candidate| {
        let mut normalized = value
            .bytes()
            .filter(|byte| !matches!(byte, b'_' | b'-' | b'.'));
        let mut expected = candidate.bytes();
        loop {
            match (normalized.next(), expected.next()) {
                (None, None) => return true,
                (Some(actual), Some(wanted)) if actual.eq_ignore_ascii_case(&wanted) => {}
                _ => return false,
            }
        }
    })
}

fn skip_spaces(bytes: &[u8], mut index: usize) -> Option<usize> {
    while matches!(bytes.get(index), Some(b' ')) {
        index = index.checked_add(1)?;
    }
    Some(index)
}

fn assignment_value_end(bytes: &[u8], start: usize) -> Option<usize> {
    let marker_end = start.checked_add(REDACTION_MARKER.len())?;
    let starts_with_marker = bytes
        .get(start..marker_end)
        .is_some_and(|candidate| candidate == REDACTION_MARKER.as_bytes());
    if starts_with_marker {
        return unquoted_assignment_end(bytes, marker_end);
    }
    let first = *bytes.get(start)?;
    if matches!(first, b'"' | b'\'') {
        let mut index = start.checked_add(1)?;
        while let Some(byte) = bytes.get(index) {
            if *byte == first {
                return index.checked_add(1);
            }
            index = index.checked_add(1)?;
        }
        return Some(bytes.len());
    }
    unquoted_assignment_end(bytes, start)
}

fn unquoted_assignment_end(bytes: &[u8], start: usize) -> Option<usize> {
    let mut index = start;
    while let Some(byte) = bytes.get(index) {
        if matches!(byte, b',' | b';' | b'|' | b'}' | b')' | b']') {
            break;
        }
        index = index.checked_add(1)?;
    }
    Some(index)
}

fn user_path(raw: &str, cursor: usize) -> Option<(&'static str, usize)> {
    if !is_word_boundary(raw, cursor) {
        return None;
    }
    let remainder = raw.as_bytes().get(cursor..)?;
    let (prefix, replacement, separator) = if starts_ignore_ascii_case(remainder, b"c:\\users\\") {
        (b"c:\\users\\".as_slice(), USERPROFILE_MARKER, b'\\')
    } else if starts_ignore_ascii_case(remainder, b"c:/users/") {
        (b"c:/users/".as_slice(), USERPROFILE_MARKER, b'/')
    } else if starts_ignore_ascii_case(remainder, b"/home/") {
        (b"/home/".as_slice(), HOME_MARKER, b'/')
    } else if starts_ignore_ascii_case(remainder, b"/users/") {
        (b"/users/".as_slice(), HOME_MARKER, b'/')
    } else {
        return None;
    };

    let username_start = cursor.checked_add(prefix.len())?;
    let mut end = username_start;
    while let Some(byte) = raw.as_bytes().get(end) {
        if *byte == separator || is_path_delimiter(*byte) {
            break;
        }
        end = end.checked_add(1)?;
    }
    Some((replacement, end))
}

fn is_word_boundary(value: &str, index: usize) -> bool {
    let prefix = value.get(..index).unwrap_or("");
    prefix
        .chars()
        .next_back()
        .is_none_or(|character| !character.is_ascii_alphanumeric())
}

fn is_path_delimiter(byte: u8) -> bool {
    byte.is_ascii_whitespace()
        || matches!(
            byte,
            b',' | b';' | b'|' | b'"' | b'\'' | b')' | b'(' | b'}' | b'{' | b'[' | b']'
        )
}

fn starts_ignore_ascii_case(haystack: &[u8], needle: &[u8]) -> bool {
    haystack
        .get(..needle.len())
        .is_some_and(|candidate| candidate.eq_ignore_ascii_case(needle))
}
