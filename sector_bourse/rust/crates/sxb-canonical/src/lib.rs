//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-canonical/src/lib.rs
//! Crate：sxb-canonical
//!
//! 职责：
//!   提供跨语言共享的确定性规范字节写入器，覆盖文本长度、标签、大端整数、列表和 SHA-256 引用。
//!
//! 边界与不变量：
//!   只接受不可变值并产生字节或哈希，不访问游戏、UI、文件、存档或 JNI。
//!
//! 已知风险：
//!   字段顺序、领域标签、长度宽度或哈希校验变化都会破坏持久化 schema 兼容。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
#![deny(missing_docs)]

use sha2::{Digest, Sha256};
use std::error::Error;
use std::fmt::{Display, Formatter};

mod binary_snapshot;

pub use binary_snapshot::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotError, BinarySnapshotKind,
    BINARY_SNAPSHOT_FORMAT_VERSION, BINARY_SNAPSHOT_HEADER_BYTES,
    BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};

/// 规范编码失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CanonicalError {
    /// 文本值包含 ISO 控制字符。
    ControlCharacter,
    /// 文本或集合长度超过规范无符号 32 位范围。
    LengthOverflow,
    /// 哈希引用不是精确的 64 位小写十六进制字符。
    InvalidHashReference,
}

impl Display for CanonicalError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::ControlCharacter => formatter.write_str("text contains a control character"),
            Self::LengthOverflow => formatter.write_str("canonical length overflows u32"),
            Self::InvalidHashReference => {
                formatter.write_str("hash reference must be 64 lower-case hexadecimal characters")
            }
        }
    }
}

impl Error for CanonicalError {}

/// 针对一个哈希域的增量规范写入器。
#[derive(Clone, Debug)]
pub struct CanonicalWriter {
    bytes: Vec<u8>,
}

impl CanonicalWriter {
    /// 通过写入领域标签开始一个规范对象。
    pub fn new(domain: &str) -> Result<Self, CanonicalError> {
        let mut writer = Self {
            bytes: Vec::with_capacity(1024),
        };
        writer.text(domain)?;
        Ok(writer)
    }

    /// 写入一个无符号 32 位字段。
    pub fn unsigned_int(&mut self, tag: &str, value: u32) -> Result<(), CanonicalError> {
        self.text(tag)?;
        self.bytes.extend_from_slice(&value.to_be_bytes());
        Ok(())
    }

    /// 写入一个有符号 64 位字段。
    pub fn signed_long(&mut self, tag: &str, value: i64) -> Result<(), CanonicalError> {
        self.text(tag)?;
        self.bytes.extend_from_slice(&value.to_be_bytes());
        Ok(())
    }

    /// 写入一个不带字段标签的无符号 32 位值。
    #[must_use]
    pub fn raw_unsigned_int(mut self, value: u32) -> Self {
        self.bytes.extend_from_slice(&value.to_be_bytes());
        self
    }

    /// 写入一个不带字段标签的有符号 64 位值。
    #[must_use]
    pub fn raw_signed_long(mut self, value: i64) -> Self {
        self.bytes.extend_from_slice(&value.to_be_bytes());
        self
    }

    /// 使用规范存在标记写入可选有符号 64 位字段。
    pub fn optional_signed_long(
        &mut self,
        tag: &str,
        value: Option<i64>,
    ) -> Result<(), CanonicalError> {
        self.text(tag)?;
        match value {
            None => self.bytes.push(0),
            Some(value) => {
                self.bytes.push(1);
                self.bytes.extend_from_slice(&value.to_be_bytes());
            }
        }
        Ok(())
    }

    /// 写入带长度前缀的 UTF-8 文本字段。
    pub fn text(&mut self, value: &str) -> Result<(), CanonicalError> {
        if value.chars().any(char::is_control) {
            return Err(CanonicalError::ControlCharacter);
        }
        let bytes = value.as_bytes();
        let length = u32::try_from(bytes.len()).map_err(|_| CanonicalError::LengthOverflow)?;
        self.bytes.extend_from_slice(&length.to_be_bytes());
        self.bytes.extend_from_slice(bytes);
        Ok(())
    }

    /// 写入一个可选的带长度前缀 UTF-8 文本字段。
    pub fn optional_text(&mut self, tag: &str, value: Option<&str>) -> Result<(), CanonicalError> {
        self.text(tag)?;
        match value {
            None => self.bytes.push(0),
            Some(value) => {
                self.bytes.push(1);
                self.text(value)?;
            }
        }
        Ok(())
    }

    /// 先写入非空标签，再写入严格小写 SHA-256 引用。
    pub fn hash_reference(&mut self, tag: &str, value: &str) -> Result<(), CanonicalError> {
        self.text(tag)?;
        if value.len() != 64
            || !value
                .bytes()
                .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        {
            return Err(CanonicalError::InvalidHashReference);
        }
        for pair in value.as_bytes().chunks_exact(2) {
            let high = lower_hex_nibble(pair[0])?;
            let low = lower_hex_nibble(pair[1])?;
            let byte = high
                .checked_shl(4)
                .ok_or(CanonicalError::InvalidHashReference)?
                | low;
            self.bytes.push(byte);
        }
        Ok(())
    }

    /// 使用原始哈希字节写入可选小写 SHA-256 引用。
    pub fn optional_hash_reference(
        &mut self,
        tag: &str,
        value: Option<&str>,
    ) -> Result<(), CanonicalError> {
        self.text(tag)?;
        match value {
            None => self.bytes.push(0),
            Some(value) => {
                self.bytes.push(1);
                if value.len() != 64
                    || !value
                        .bytes()
                        .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
                {
                    return Err(CanonicalError::InvalidHashReference);
                }
                for pair in value.as_bytes().chunks_exact(2) {
                    let high = lower_hex_nibble(pair[0])?;
                    let low = lower_hex_nibble(pair[1])?;
                    let byte = high
                        .checked_shl(4)
                        .ok_or(CanonicalError::InvalidHashReference)?
                        | low;
                    self.bytes.push(byte);
                }
            }
        }
        Ok(())
    }

    /// 写入标签、文本列表长度和规范文本元素。
    pub fn text_list(&mut self, tag: &str, values: &[&str]) -> Result<(), CanonicalError> {
        self.text(tag)?;
        let length = u32::try_from(values.len()).map_err(|_| CanonicalError::LengthOverflow)?;
        self.bytes.extend_from_slice(&length.to_be_bytes());
        for value in values {
            self.text(value)?;
        }
        Ok(())
    }

    /// 写入标签、有符号长整数列表长度和大端元素。
    pub fn signed_long_list(&mut self, tag: &str, values: &[i64]) -> Result<(), CanonicalError> {
        self.text(tag)?;
        let length = u32::try_from(values.len()).map_err(|_| CanonicalError::LengthOverflow)?;
        self.bytes.extend_from_slice(&length.to_be_bytes());
        for value in values {
            self.bytes.extend_from_slice(&value.to_be_bytes());
        }
        Ok(())
    }

    /// 返回最终规范字节。
    #[must_use]
    pub fn into_bytes(self) -> Vec<u8> {
        self.bytes
    }

    /// 返回规范字节的小写 SHA-256 十六进制摘要。
    #[must_use]
    pub fn finish_hex(self) -> String {
        let digest = Sha256::digest(self.bytes);
        let mut output = String::with_capacity(64);
        for byte in digest {
            output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
            output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
        }
        output
    }
}

fn lower_hex_nibble(value: u8) -> Result<u8, CanonicalError> {
    match value {
        b'0'..=b'9' => value
            .checked_sub(b'0')
            .ok_or(CanonicalError::InvalidHashReference),
        b'a'..=b'f' => value
            .checked_sub(b'a')
            .and_then(|nibble| nibble.checked_add(10))
            .ok_or(CanonicalError::InvalidHashReference),
        _ => Err(CanonicalError::InvalidHashReference),
    }
}

#[cfg(test)]
mod tests {
    use super::{CanonicalError, CanonicalWriter};
    use std::io;

    #[test]
    fn canonical_bytes_are_length_prefixed_and_big_endian() {
        let writer = CanonicalWriter::new("D").and_then(|mut current| {
            current.unsigned_int("u", 0x0102_0304)?;
            current.signed_long("l", 0x0102_0304_0506_0708)?;
            Ok(current)
        });
        let bytes = match writer {
            Ok(value) => value.into_bytes(),
            Err(error) => format!("unexpected error: {error}").into_bytes(),
        };
        assert_eq!(
            bytes,
            vec![
                0, 0, 0, 1, b'D', 0, 0, 0, 1, b'u', 1, 2, 3, 4, 0, 0, 0, 1, b'l', 1, 2, 3, 4, 5, 6,
                7, 8
            ]
        );
    }

    #[test]
    fn control_text_and_uppercase_hash_refs_are_rejected() {
        assert_eq!(
            CanonicalWriter::new("D").and_then(|mut value| value.text("a\nb")),
            Err(CanonicalError::ControlCharacter)
        );
        let uppercase = "A".repeat(64);
        assert_eq!(
            CanonicalWriter::new("D")
                .and_then(|mut value| value.hash_reference("hash", &uppercase)),
            Err(CanonicalError::InvalidHashReference)
        );
    }

    #[test]
    fn digest_is_lower_case_and_stable() {
        let digest = match CanonicalWriter::new("DOMAIN") {
            Ok(value) => value.finish_hex(),
            Err(error) => format!("error:{error}"),
        };
        assert_eq!(digest.len(), 64);
        assert!(digest
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)));
    }

    #[test]
    fn shared_java_rust_fixture_matches() -> Result<(), Box<dyn std::error::Error>> {
        let fixture = include_str!("../../../fixtures/canonical/simple-v1.properties");
        fn value<'a>(fixture: &'a str, key: &str) -> Result<&'a str, io::Error> {
            fixture
                .lines()
                .find_map(|line| line.strip_prefix(&format!("{key}=")))
                .ok_or_else(|| {
                    io::Error::new(
                        io::ErrorKind::InvalidData,
                        format!("missing fixture key {key}"),
                    )
                })
        }

        let mut writer = CanonicalWriter::new(value(fixture, "domain")?)?;
        writer.unsigned_int(
            value(fixture, "unsignedTag")?,
            value(fixture, "unsignedValue")?.parse()?,
        )?;
        writer.signed_long(
            value(fixture, "longTag")?,
            value(fixture, "longValue")?.parse()?,
        )?;
        assert_eq!(writer.finish_hex(), value(fixture, "expectedSha256")?);
        Ok(())
    }
}
