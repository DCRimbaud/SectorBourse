//! Rust 权威存档中的 JOURNAL 域 owner payload。
//!
//! 载荷携带期初余额账本、钱包账本、两者组合后的精确规范 JSON 及各自哈希，并绑定一个显式
//! generation。解码通过各子 owner 解码器重建值，复核所有 payload 哈希和 generation provenance，
//! 再要求逐字节规范重编码一致。
//!
//! 本模块不写物理 StateStore、不访问文件、游戏、JNI 或存档回调。子账本本身没有 generation
//! 字段，混合 generation 只能由本 owner envelope 的持久化与解码拒绝。
//!
//! 最近修改：2026-12-12

use crate::{
    decode_opening_journal, decode_sector_bourse_journal, decode_wallet_journal,
    encode_opening_journal, encode_sector_bourse_journal, encode_wallet_journal, ApplicationError,
    ApplicationErrorCode, OpeningBalanceIntentJournalSnapshotV1, SectorBourseJournalSnapshotV1,
    WalletSagaJournalSnapshotV1,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use sxb_canonical::CanonicalWriter;
use sxb_types::GenerationId;

const SCHEMA_VERSION: u32 = 1;
const CANONICAL_ENCODING_VERSION: u32 = 1;
const MAX_CANONICAL_BYTES: usize = 64 * 1024 * 1024;
const OWNER_KIND: &str = "RUST_AUTHORITY_JOURNAL_V1";
const OWNER_HASH_DOMAIN: &str = "SXB_RUST_AUTHORITY_JOURNAL_OWNER_V1";

/// 绑定到代 JOURNAL-域 owner 载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RustAuthorityJournalOwnerV1 {
    generation_id: GenerationId,
    opening_balance: OpeningBalanceIntentJournalSnapshotV1,
    opening_balance_payload: String,
    opening_balance_payload_hash: String,
    wallet_journal: WalletSagaJournalSnapshotV1,
    wallet_journal_payload: String,
    wallet_journal_payload_hash: String,
    journal: SectorBourseJournalSnapshotV1,
    journal_payload: String,
    journal_payload_hash: String,
    owner_hash: String,
}

impl RustAuthorityJournalOwnerV1 {
    /// 把期初余额与钱包账本绑定到一个保存 generation。
    pub fn new(
        generation_id: GenerationId,
        opening_balance: OpeningBalanceIntentJournalSnapshotV1,
        wallet_journal: WalletSagaJournalSnapshotV1,
    ) -> Result<Self, ApplicationError> {
        let opening_balance_payload = encode_opening_journal(&opening_balance)?;
        let wallet_journal_payload = encode_wallet_journal(&wallet_journal)?;
        let journal =
            SectorBourseJournalSnapshotV1::new(opening_balance.clone(), wallet_journal.clone())?;
        let journal_payload = encode_sector_bourse_journal(&journal)?;
        let mut value = Self {
            generation_id,
            opening_balance,
            opening_balance_payload_hash: sha256_hex(opening_balance_payload.as_bytes()),
            opening_balance_payload,
            wallet_journal,
            wallet_journal_payload_hash: sha256_hex(wallet_journal_payload.as_bytes()),
            wallet_journal_payload,
            journal,
            journal_payload_hash: sha256_hex(journal_payload.as_bytes()),
            journal_payload,
            owner_hash: String::new(),
        };
        value.owner_hash = value.compute_owner_hash()?;
        let encoded = value.encode()?;
        check_size(encoded.len())?;
        Ok(value)
    }

    /// 解码一个精确规范 JOURNAL owner 且要求预期代。
    pub fn decode(
        source: &str,
        expected_generation: GenerationId,
    ) -> Result<Self, ApplicationError> {
        check_size(source.len())?;
        let dto: JournalOwnerDto = serde_json::from_str(source).map_err(|error| {
            failure(format!(
                "Rust authority JOURNAL owner JSON decoding failed: {error}"
            ))
        })?;
        if dto.schema_version != SCHEMA_VERSION
            || dto.canonical_encoding_version != CANONICAL_ENCODING_VERSION
            || dto.owner_kind != OWNER_KIND
        {
            return Err(failure("Rust authority JOURNAL owner schema mismatch"));
        }
        let generation_id = GenerationId::parse(&dto.generation_id).map_err(|error| {
            failure(format!(
                "Rust authority JOURNAL owner generation is invalid: {error}"
            ))
        })?;
        if generation_id != expected_generation {
            return Err(failure(format!(
                "Rust authority JOURNAL owner generation mismatch: expected {expected_generation}, actual {generation_id}"
            )));
        }
        require_hash(
            &dto.opening_balance_payload_hash,
            "openingBalancePayloadHash",
        )?;
        require_hash(&dto.wallet_journal_payload_hash, "walletJournalPayloadHash")?;
        require_hash(&dto.journal_payload_hash, "journalPayloadHash")?;
        require_hash(&dto.owner_hash, "ownerHash")?;
        if sha256_hex(dto.opening_balance_payload.as_bytes()) != dto.opening_balance_payload_hash {
            return Err(failure("opening-balance payload hash mismatch"));
        }
        if sha256_hex(dto.wallet_journal_payload.as_bytes()) != dto.wallet_journal_payload_hash {
            return Err(failure("wallet-journal payload hash mismatch"));
        }
        if sha256_hex(dto.journal_payload.as_bytes()) != dto.journal_payload_hash {
            return Err(failure("combined journal payload hash mismatch"));
        }
        let opening_balance = decode_opening_journal(&dto.opening_balance_payload)?;
        if encode_opening_journal(&opening_balance)? != dto.opening_balance_payload {
            return Err(failure(
                "opening-balance payload is not exact canonical JSON",
            ));
        }
        let wallet_journal = decode_wallet_journal(&dto.wallet_journal_payload)?;
        if encode_wallet_journal(&wallet_journal)? != dto.wallet_journal_payload {
            return Err(failure(
                "wallet-journal payload is not exact canonical JSON",
            ));
        }
        let journal = decode_sector_bourse_journal(&dto.journal_payload)?;
        if journal.opening_balance() != &opening_balance
            || journal.wallet_journal() != &wallet_journal
        {
            return Err(failure(
                "combined journal does not match the generation-bound child journals",
            ));
        }
        let canonical_journal = encode_sector_bourse_journal(&journal)?;
        if canonical_journal != dto.journal_payload {
            return Err(failure(
                "combined journal does not match the generation-bound child journals",
            ));
        }
        let value = Self {
            generation_id,
            opening_balance,
            opening_balance_payload: dto.opening_balance_payload,
            opening_balance_payload_hash: dto.opening_balance_payload_hash,
            wallet_journal,
            wallet_journal_payload: dto.wallet_journal_payload,
            wallet_journal_payload_hash: dto.wallet_journal_payload_hash,
            journal,
            journal_payload: dto.journal_payload,
            journal_payload_hash: dto.journal_payload_hash,
            owner_hash: dto.owner_hash,
        };
        if value.compute_owner_hash()? != value.owner_hash {
            return Err(failure("Rust authority JOURNAL owner hash mismatch"));
        }
        if value.encode()? != source {
            return Err(failure(
                "Rust authority JOURNAL owner is not exact canonical JSON",
            ));
        }
        Ok(value)
    }

    /// 编码精确规范 JOURNAL owner 载荷。
    pub fn encode(&self) -> Result<String, ApplicationError> {
        let encoded = serde_json::to_string(&JournalOwnerDto {
            schema_version: SCHEMA_VERSION,
            canonical_encoding_version: CANONICAL_ENCODING_VERSION,
            generation_id: self.generation_id.to_string(),
            owner_kind: OWNER_KIND.to_owned(),
            opening_balance_payload: self.opening_balance_payload.clone(),
            opening_balance_payload_hash: self.opening_balance_payload_hash.clone(),
            wallet_journal_payload: self.wallet_journal_payload.clone(),
            wallet_journal_payload_hash: self.wallet_journal_payload_hash.clone(),
            journal_payload: self.journal_payload.clone(),
            journal_payload_hash: self.journal_payload_hash.clone(),
            owner_hash: self.owner_hash.clone(),
        })
        .map_err(|error| {
            failure(format!(
                "Rust authority JOURNAL owner JSON encoding failed: {error}"
            ))
        })?;
        check_size(encoded.len())?;
        Ok(encoded)
    }

    /// 返回 provenance 代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回强类型 opening-balance journal。
    #[must_use]
    pub const fn opening_balance(&self) -> &OpeningBalanceIntentJournalSnapshotV1 {
        &self.opening_balance
    }

    /// 返回精确 opening-balance 规范载荷。
    #[must_use]
    pub fn opening_balance_payload(&self) -> &str {
        &self.opening_balance_payload
    }

    /// 返回 opening-balance 载荷哈希。
    #[must_use]
    pub fn opening_balance_payload_hash(&self) -> &str {
        &self.opening_balance_payload_hash
    }

    /// 返回强类型 wallet journal。
    #[must_use]
    pub const fn wallet_journal(&self) -> &WalletSagaJournalSnapshotV1 {
        &self.wallet_journal
    }

    /// 返回精确 wallet-journal 规范载荷。
    #[must_use]
    pub fn wallet_journal_payload(&self) -> &str {
        &self.wallet_journal_payload
    }

    /// 返回 wallet-journal 载荷哈希。
    #[must_use]
    pub fn wallet_journal_payload_hash(&self) -> &str {
        &self.wallet_journal_payload_hash
    }

    /// 返回强类型 combined journal。
    #[must_use]
    pub const fn journal(&self) -> &SectorBourseJournalSnapshotV1 {
        &self.journal
    }

    /// 返回精确 combined-journal 规范载荷。
    #[must_use]
    pub fn journal_payload(&self) -> &str {
        &self.journal_payload
    }

    /// 返回 combined-journal 载荷哈希。
    #[must_use]
    pub fn journal_payload_hash(&self) -> &str {
        &self.journal_payload_hash
    }

    /// 返回绑定到代 owner 哈希。
    #[must_use]
    pub fn owner_hash(&self) -> &str {
        &self.owner_hash
    }

    fn compute_owner_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = CanonicalWriter::new(OWNER_HASH_DOMAIN).map_err(canonical)?;
        writer
            .unsigned_int("schemaVersion", SCHEMA_VERSION)
            .and_then(|()| {
                writer.unsigned_int("canonicalEncodingVersion", CANONICAL_ENCODING_VERSION)
            })
            .map_err(canonical)?;
        text(&mut writer, OWNER_KIND)?;
        text(&mut writer, &self.generation_id.to_string())?;
        writer
            .hash_reference(
                "openingBalancePayloadHash",
                &self.opening_balance_payload_hash,
            )
            .and_then(|()| {
                writer.hash_reference(
                    "walletJournalPayloadHash",
                    &self.wallet_journal_payload_hash,
                )
            })
            .and_then(|()| writer.hash_reference("journalPayloadHash", &self.journal_payload_hash))
            .map_err(canonical)?;
        Ok(writer.finish_hex())
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct JournalOwnerDto {
    schema_version: u32,
    canonical_encoding_version: u32,
    generation_id: String,
    owner_kind: String,
    opening_balance_payload: String,
    opening_balance_payload_hash: String,
    wallet_journal_payload: String,
    wallet_journal_payload_hash: String,
    journal_payload: String,
    journal_payload_hash: String,
    owner_hash: String,
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ApplicationError> {
    writer.text(value).map_err(canonical)
}

fn canonical(error: sxb_canonical::CanonicalError) -> ApplicationError {
    failure(format!(
        "Rust authority JOURNAL owner canonical encoding failed: {error}"
    ))
}

fn require_hash(value: &str, label: &str) -> Result<(), ApplicationError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(failure(format!(
            "{label} must be 64 lower-case hexadecimal characters"
        )));
    }
    Ok(())
}

fn check_size(length: usize) -> Result<(), ApplicationError> {
    if length > MAX_CANONICAL_BYTES {
        return Err(failure(format!(
            "Rust authority JOURNAL owner exceeds the {MAX_CANONICAL_BYTES}-byte limit"
        )));
    }
    Ok(())
}

fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut result = String::with_capacity(64);
    for value in digest {
        result.push(char::from_digit(u32::from(value >> 4), 16).unwrap_or('0'));
        result.push(char::from_digit(u32::from(value & 0x0f), 16).unwrap_or('0'));
    }
    result
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}
