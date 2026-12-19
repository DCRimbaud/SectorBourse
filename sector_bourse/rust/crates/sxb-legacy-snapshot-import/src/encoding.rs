//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/encoding.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   提供旧快照哈希、规范 JSON 字符串转义、标识校验与 `SXBL1`/`SXBZ1` 压缩载体的只读还原。
//!
//! 边界与不变量：
//!   不解释业务字段、不写持久化，也不猜测未知压缩格式；非法 Base64、LZ/Deflate token 或 UTF-8 全部拒绝。
//!
//! 已知风险：
//!   旧压缩格式展开使用 128 MiB 兼容保护阈值，只限制单份旧格式展开，不代表业务状态容量上限。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use flate2::{Decompress, FlushDecompress, Status};
use sha2::{Digest, Sha256};

pub(crate) const SXBL1_PREFIX: &str = "SXBL1:";
pub(crate) const SXBZ1_PREFIX: &str = "SXBZ1:";
pub(crate) const SXBL1_CODEC_ID: &str = "SXBL1";
pub(crate) const SXBZ1_CODEC_ID: &str = "SXBZ1";
pub(crate) const MAX_LEGACY_EXPANSION_BYTES: usize = 128 * 1024 * 1024;

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum DecompressionFailure {
    Invalid(String),
    ExpansionLimitExceeded,
}

pub(crate) fn prefixed_sha256_bytes(value: &[u8]) -> String {
    format!("sha256:{}", raw_sha256_bytes(value))
}

pub(crate) fn hash_text(value: &str) -> String {
    prefixed_sha256_bytes(value.as_bytes())
}

pub(crate) fn raw_sha256_bytes(value: &[u8]) -> String {
    lower_hex(&Sha256::digest(value))
}

pub(crate) fn is_prefixed_sha256(value: &str) -> bool {
    value.strip_prefix("sha256:").is_some_and(is_lower_hex_64)
}

pub(crate) fn is_raw_sha256(value: &str) -> bool {
    is_lower_hex_64(value)
}

pub(crate) fn is_generation_id(value: &str) -> bool {
    value.len() == 10 && value.bytes().all(|byte| byte.is_ascii_digit())
}

pub(crate) fn is_visible_ascii(value: &str) -> bool {
    value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
}

pub(crate) fn contains_control(value: &str) -> bool {
    value.chars().any(char::is_control)
}

pub(crate) fn append_json_string(target: &mut String, value: &str) {
    target.push('"');
    for character in value.chars() {
        match character {
            '"' => target.push_str("\\\""),
            '\\' => target.push_str("\\\\"),
            '\u{08}' => target.push_str("\\b"),
            '\u{0c}' => target.push_str("\\f"),
            '\n' => target.push_str("\\n"),
            '\r' => target.push_str("\\r"),
            '\t' => target.push_str("\\t"),
            '\u{0000}'..='\u{001f}' => {
                use std::fmt::Write as _;
                let _ = write!(target, "\\u{:04x}", u32::from(character));
            }
            _ => target.push(character),
        }
    }
    target.push('"');
}

pub(crate) fn stored_codec_id(payload: &str) -> Option<&'static str> {
    if payload.starts_with(SXBL1_PREFIX) {
        Some(SXBL1_CODEC_ID)
    } else if payload.starts_with(SXBZ1_PREFIX) {
        Some(SXBZ1_CODEC_ID)
    } else {
        None
    }
}

pub(crate) fn decompress_stored(
    stored: &str,
) -> Result<(String, &'static str), DecompressionFailure> {
    if stored.starts_with(SXBL1_PREFIX) {
        return decompress_sxbl1(stored).map(|value| (value, SXBL1_CODEC_ID));
    }
    if stored.starts_with(SXBZ1_PREFIX) {
        return decompress_sxbz1(stored).map(|value| (value, SXBZ1_CODEC_ID));
    }
    Err(DecompressionFailure::Invalid(
        "旧格式压缩载荷缺少受支持的前缀".to_owned(),
    ))
}

pub(crate) fn decompress_sxbl1(stored: &str) -> Result<String, DecompressionFailure> {
    let Some(encoded) = stored.strip_prefix(SXBL1_PREFIX) else {
        return Err(DecompressionFailure::Invalid(
            "SXBL1 payload prefix is invalid".to_owned(),
        ));
    };
    let compressed = decode_base64(encoded).map_err(DecompressionFailure::Invalid)?;
    let bytes = decompress_lz_with_limit(&compressed, MAX_LEGACY_EXPANSION_BYTES)?;
    String::from_utf8(bytes)
        .map_err(|_| DecompressionFailure::Invalid("SXBL1 展开结果不是合法 UTF-8".to_owned()))
}

pub(crate) fn decompress_sxbz1(stored: &str) -> Result<String, DecompressionFailure> {
    let Some(encoded) = stored.strip_prefix(SXBZ1_PREFIX) else {
        return Err(DecompressionFailure::Invalid(
            "SXBZ1 payload prefix is invalid".to_owned(),
        ));
    };
    let compressed = decode_legacy_base64(encoded).map_err(DecompressionFailure::Invalid)?;
    let bytes = decompress_legacy_deflate_with_limit(&compressed, MAX_LEGACY_EXPANSION_BYTES)?;
    String::from_utf8(bytes)
        .map_err(|_| DecompressionFailure::Invalid("SXBZ1 展开结果不是合法 UTF-8".to_owned()))
}

fn decompress_lz_with_limit(source: &[u8], limit: usize) -> Result<Vec<u8>, DecompressionFailure> {
    let mut output = Vec::new();
    let mut position = 0usize;
    while position < source.len() {
        let control = source[position];
        position = position
            .checked_add(1)
            .ok_or_else(|| DecompressionFailure::Invalid("SXBL1 token 位置溢出".to_owned()))?;
        if control < 0x80 {
            let length = usize::from(control) + 1;
            let end = position.checked_add(length).ok_or_else(|| {
                DecompressionFailure::Invalid("SXBL1 literal 长度溢出".to_owned())
            })?;
            if end > source.len() {
                return Err(DecompressionFailure::Invalid(
                    "SXBL1 literal token 提前结束".to_owned(),
                ));
            }
            if output.len().saturating_add(length) > limit {
                return Err(DecompressionFailure::ExpansionLimitExceeded);
            }
            output.extend_from_slice(&source[position..end]);
            position = end;
            continue;
        }
        let length = usize::from(control & 0x7f) + 4;
        if source.len().saturating_sub(position) < 2 {
            return Err(DecompressionFailure::Invalid(
                "SXBL1 match token 缺少距离".to_owned(),
            ));
        }
        let distance_minus_one =
            u16::from(source[position]) | (u16::from(source[position.saturating_add(1)]) << 8);
        position = position
            .checked_add(2)
            .ok_or_else(|| DecompressionFailure::Invalid("SXBL1 match 位置溢出".to_owned()))?;
        let distance = usize::from(distance_minus_one) + 1;
        if distance > output.len() {
            return Err(DecompressionFailure::Invalid(
                "SXBL1 match distance 超出已展开输出".to_owned(),
            ));
        }
        for _ in 0..length {
            if output.len() >= limit {
                return Err(DecompressionFailure::ExpansionLimitExceeded);
            }
            let index = output.len().checked_sub(distance).ok_or_else(|| {
                DecompressionFailure::Invalid("SXBL1 match distance 无效".to_owned())
            })?;
            let byte = output[index];
            output.push(byte);
        }
    }
    Ok(output)
}

fn decompress_legacy_deflate_with_limit(
    source: &[u8],
    limit: usize,
) -> Result<Vec<u8>, DecompressionFailure> {
    let mut decoder = Decompress::new(false);
    let mut output = Vec::new();
    let mut input_offset = 0usize;
    let mut scratch = [0u8; 8192];
    loop {
        let before_input = decoder.total_in();
        let before_output = decoder.total_out();
        let status = decoder
            .decompress(&source[input_offset..], &mut scratch, FlushDecompress::None)
            .map_err(|error| {
                DecompressionFailure::Invalid(format!("SXBZ1 Deflate 流无法解压：{error}"))
            })?;
        let consumed = usize::try_from(decoder.total_in().saturating_sub(before_input))
            .map_err(|_| DecompressionFailure::Invalid("SXBZ1 输入位置溢出".to_owned()))?;
        let produced = usize::try_from(decoder.total_out().saturating_sub(before_output))
            .map_err(|_| DecompressionFailure::Invalid("SXBZ1 输出位置溢出".to_owned()))?;
        input_offset = input_offset
            .checked_add(consumed)
            .ok_or_else(|| DecompressionFailure::Invalid("SXBZ1 输入位置溢出".to_owned()))?;
        if output.len().saturating_add(produced) > limit {
            return Err(DecompressionFailure::ExpansionLimitExceeded);
        }
        output.extend_from_slice(&scratch[..produced]);
        match status {
            Status::StreamEnd => {
                if input_offset != source.len() {
                    return Err(DecompressionFailure::Invalid(
                        "SXBZ1 Deflate 流之后存在尾随字节".to_owned(),
                    ));
                }
                return Ok(output);
            }
            Status::Ok | Status::BufError => {
                if consumed == 0 && produced == 0 {
                    return Err(DecompressionFailure::Invalid(
                        "SXBZ1 Deflate 流提前结束或无法继续".to_owned(),
                    ));
                }
            }
        }
    }
}

fn decode_base64(source: &str) -> Result<Vec<u8>, String> {
    if source.is_empty() || (source.len() & 3) != 0 {
        return Err("SXBL1 Base64 长度无效".to_owned());
    }
    let bytes = source.as_bytes();
    let mut output = Vec::new();
    let chunk_count = source.len() / 4;
    for (chunk_index, chunk) in bytes.chunks_exact(4).enumerate() {
        let last = chunk_index == chunk_count.saturating_sub(1);
        let first = base64_value(chunk[0]).ok_or_else(|| "SXBL1 Base64 字符无效".to_owned())?;
        let second = base64_value(chunk[1]).ok_or_else(|| "SXBL1 Base64 字符无效".to_owned())?;
        if chunk[2] == b'=' {
            if !last || chunk[3] != b'=' || (second & 0x0f) != 0 {
                return Err("SXBL1 Base64 填充无效".to_owned());
            }
            output.push((first << 2) | (second >> 4));
            continue;
        }
        let third = base64_value(chunk[2]).ok_or_else(|| "SXBL1 Base64 字符无效".to_owned())?;
        output.push((first << 2) | (second >> 4));
        output.push((second << 4) | (third >> 2));
        if chunk[3] == b'=' {
            if !last || (third & 0x03) != 0 {
                return Err("SXBL1 Base64 填充无效".to_owned());
            }
            continue;
        }
        let fourth = base64_value(chunk[3]).ok_or_else(|| "SXBL1 Base64 字符无效".to_owned())?;
        output.push((third << 6) | fourth);
    }
    Ok(output)
}

fn decode_legacy_base64(source: &str) -> Result<Vec<u8>, String> {
    if source.is_empty() || source.contains('=') {
        return decode_base64(source);
    }
    match source.len() & 3 {
        0 => decode_base64(source),
        2 => decode_base64(&format!("{source}==")),
        3 => decode_base64(&format!("{source}=")),
        _ => Err("SXBZ1 Base64 长度无效".to_owned()),
    }
}

fn base64_value(value: u8) -> Option<u8> {
    match value {
        b'A'..=b'Z' => Some(value.wrapping_sub(b'A')),
        b'a'..=b'z' => Some(value.wrapping_sub(b'a').wrapping_add(26)),
        b'0'..=b'9' => Some(value.wrapping_sub(b'0').wrapping_add(52)),
        b'+' => Some(62),
        b'/' => Some(63),
        _ => None,
    }
}

fn is_lower_hex_64(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn lower_hex(value: &[u8]) -> String {
    let mut output = String::with_capacity(value.len().saturating_mul(2));
    for byte in value {
        use std::fmt::Write as _;
        let _ = write!(&mut output, "{byte:02x}");
    }
    output
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::DeflateEncoder;
    use flate2::Compression;
    use std::io::Write as _;

    #[test]
    fn sxbl1_decodes_literals_and_overlapping_matches() -> Result<(), String> {
        let compressed = [0x03, b'a', b'b', b'c', b'd', 0x81, 0x03, 0x00];
        assert_eq!(
            decompress_lz_with_limit(&compressed, MAX_LEGACY_EXPANSION_BYTES)
                .map_err(|failure| format!("{failure:?}"))?,
            b"abcdabcda"
        );
        Ok(())
    }

    #[test]
    fn base64_rejects_invalid_padding() {
        assert!(decode_base64("A===").is_err());
        assert!(decode_base64("abc").is_err());
        assert_eq!(decode_legacy_base64("YWI"), Ok(b"ab".to_vec()));
        assert_eq!(decode_legacy_base64("YWI="), Ok(b"ab".to_vec()));
        assert!(decode_legacy_base64("A").is_err());
    }

    #[test]
    fn legacy_expansion_guard_is_explicit_and_not_a_business_limit() -> Result<(), String> {
        assert_eq!(MAX_LEGACY_EXPANSION_BYTES, 128 * 1024 * 1024);
        let literal = [0x02, b'a', b'b', b'c'];
        assert_eq!(
            decompress_lz_with_limit(&literal, 2),
            Err(DecompressionFailure::ExpansionLimitExceeded)
        );
        let mut encoder = DeflateEncoder::new(Vec::new(), Compression::default());
        encoder
            .write_all(&[b'a'; 4096])
            .map_err(|error| error.to_string())?;
        let compressed = encoder.finish().map_err(|error| error.to_string())?;
        assert_eq!(
            decompress_legacy_deflate_with_limit(&compressed, 1024),
            Err(DecompressionFailure::ExpansionLimitExceeded)
        );
        assert_eq!(
            decompress_legacy_deflate_with_limit(&compressed, 4096)
                .map_err(|failure| format!("{failure:?}"))?,
            vec![b'a'; 4096]
        );
        Ok(())
    }
}
