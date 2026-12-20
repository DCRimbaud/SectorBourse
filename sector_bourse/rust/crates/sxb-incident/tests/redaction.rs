//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/tests/redaction.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   验证敏感赋值、用户目录、正式存档文本和编码后载荷均被脱敏或拒绝。
//!
//! 边界与不变量：
//!   负例仍保持有效 SHA-256，确保解码拒绝源于脱敏或正式存档策略而非哈希错误。
//!
//! 失败语义：
//!   泄漏任意测试密钥、用户名或未脱敏赋值都会使测试失败。
//!
//! 最近修改：2026-12-20 07:33:53 +08:00
//! SXB-RUST-FILE-HEADER:END

mod common;

use common::{replace_exact, sample_package, section_span, TestResult};
use sxb_incident::{
    FormalSaveContentPolicy, IncidentCodecError, IncidentPackage, RedactedText, SectionId,
};

fn contains(haystack: &[u8], needle: &str) -> bool {
    haystack
        .windows(needle.len())
        .any(|window| window == needle.as_bytes())
}

#[test]
fn untrusted_sensitive_values_and_user_paths_are_redacted() -> TestResult {
    let raw = concat!(
        "Authorization: Bearer topsecret; ",
        "token=abc123; ",
        "session_token=def456; ",
        "C:\\Users\\Alice\\campaign.xml; ",
        "/home/bob/save; ",
        "formal_save=<save>secret</save>"
    );
    let redacted = RedactedText::from_untrusted(raw)?;
    let text = redacted.as_str();
    assert!(text.contains("[REDACTED]"));
    assert!(text.contains("%USERPROFILE%"));
    assert!(text.contains("$HOME"));
    assert!(!text.contains("topsecret"));
    assert!(!text.contains("abc123"));
    assert!(!text.contains("def456"));
    assert!(!text.contains("Alice"));
    assert!(!text.contains("bob"));
    assert!(!text.contains("<save>secret</save>"));
    Ok(())
}

#[test]
fn redaction_marker_must_end_assignment_before_appended_suffix() -> TestResult {
    let attached = RedactedText::from_untrusted("token=[REDACTED]leak_suffix; done")?;
    assert_eq!(attached.as_str(), "token=[REDACTED]; done");

    let spaced = RedactedText::from_untrusted("token=[REDACTED] still_secret")?;
    assert_eq!(spaced.as_str(), "token=[REDACTED]");

    let delimited = RedactedText::from_untrusted("token=[REDACTED]; done")?;
    assert_eq!(delimited.as_str(), "token=[REDACTED]; done");
    Ok(())
}

#[test]
fn control_characters_are_rejected_before_redaction() {
    assert_eq!(
        RedactedText::from_untrusted("line\nbreak"),
        Err(IncidentCodecError::ControlCharacter { field: "text" })
    );
    assert_eq!(
        RedactedText::from_untrusted("safe\u{202e}spoof"),
        Err(IncidentCodecError::ControlCharacter { field: "text" })
    );
}

#[test]
fn encoded_package_contains_no_secret_or_formal_save_payload() -> TestResult {
    let package = sample_package()?;
    let mut failure = package.failure().clone();
    failure.summary = RedactedText::from_untrusted(concat!(
        "Authorization: Bearer leak-token; ",
        "C:\\Users\\Alice\\campaign.xml; ",
        "formal_save=<campaign>private</campaign>"
    ))?;
    let package = IncidentPackage::new(
        package.environment().clone(),
        package.config().cloned(),
        package.ui().cloned(),
        package.recent_actions().clone(),
        failure,
    );
    assert_eq!(
        package.environment().redaction().formal_save_content(),
        FormalSaveContentPolicy::Excluded
    );

    let encoded = package.encode()?;
    assert!(contains(&encoded, "[REDACTED]"));
    assert!(contains(&encoded, "%USERPROFILE%"));
    assert!(!contains(&encoded, "leak-token"));
    assert!(!contains(&encoded, "Alice"));
    assert!(!contains(&encoded, "<campaign>private</campaign>"));
    assert!(!contains(&encoded, "PersistentData"));
    Ok(())
}

#[test]
fn decoder_rejects_unredacted_sensitive_text_with_valid_checksum() -> TestResult {
    let mut encoded = sample_package()?.encode()?;
    replace_exact(&mut encoded, b"diagnostic summary", b"token=leak_value!!")?;
    common::refresh_checksum(&mut encoded)?;
    assert_eq!(
        IncidentPackage::decode(&encoded),
        Err(IncidentCodecError::UnredactedSensitiveContent {
            field: "failure.summary",
        })
    );
    Ok(())
}

#[test]
fn formal_save_copy_policy_is_structurally_closed() -> TestResult {
    let encoded = sample_package()?.encode()?;
    let environment = section_span(&encoded, SectionId::Environment)?;

    let mut copy_flag = encoded.clone();
    common::write_bytes(&mut copy_flag, environment.end - 1, &[0])?;
    common::refresh_checksum(&mut copy_flag)?;
    assert_eq!(
        IncidentPackage::decode(&copy_flag),
        Err(IncidentCodecError::FormalSaveCopyForbidden)
    );

    let mut policy_v2 = encoded;
    common::write_bytes(&mut policy_v2, environment.end - 3, &2_u16.to_be_bytes())?;
    common::refresh_checksum(&mut policy_v2)?;
    assert_eq!(
        IncidentPackage::decode(&policy_v2),
        Err(IncidentCodecError::UnsupportedRedactionPolicyVersion(2))
    );
    Ok(())
}
