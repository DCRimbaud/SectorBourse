//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/tests/golden_wire.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   校验 Rust 编码器与 Java/Rust 共用 hex golden vector 逐字节一致，并验证固定握手和只读行情模型
//!   可从同一 golden 输入严格解码。
//!
//! 边界与不变量：
//!   golden 来源于固定 `flatc 26.12.11` 与当前 schema；fixture、协议指纹或任一固定字段变化都必须
//!   显式更新并重新通过 Java/Rust 两端验证。
//!
//! 已知风险：
//!   fixture 只覆盖一组握手和一组合法行情模型，恶意结构变体仍由单元测试和严格解码器覆盖。
//!
//! 最近修改：2026-12-20 02:59:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use sxb_protocol::{
    decode_handshake, decode_read_only_market_quote, encode_handshake,
    encode_read_only_market_quote, protocol_fingerprint_hex, Handshake, ReadOnlyMarketQuote,
};

const HANDSHAKE_GOLDEN_HEX: &str = include_str!("../../../../protocol/golden/handshake_v1.hex");
const READ_ONLY_MARKET_QUOTE_GOLDEN_HEX: &str =
    include_str!("../../../../protocol/golden/read_only_market_quote_v1.hex");

fn sample_read_only_market_quote() -> ReadOnlyMarketQuote {
    let mut quote_hash = [0u8; 32];
    for (index, byte) in quote_hash.iter_mut().enumerate() {
        *byte = index.saturating_add(0x10) as u8;
    }
    ReadOnlyMarketQuote {
        instrument_id: "equity:alpha".to_owned(),
        game_day: 12,
        state_generation: 42,
        best_bid_minor_units: 1_250,
        best_ask_minor_units: 1_260,
        last_price_minor_units: 1_255,
        quote_hash,
    }
}

fn decode_hex(input: &str) -> Vec<u8> {
    let compact = input
        .bytes()
        .filter(|byte| !byte.is_ascii_whitespace())
        .collect::<Vec<_>>();
    assert_eq!(compact.len() % 2, 0);
    let mut output = Vec::with_capacity(compact.len() / 2);
    for pair in compact.chunks_exact(2) {
        let high = hex_nibble(pair[0]);
        let low = hex_nibble(pair[1]);
        assert!(high <= 0x0f && low <= 0x0f);
        output.push((high << 4) | low);
    }
    output
}

fn hex_nibble(byte: u8) -> u8 {
    match byte {
        b'0'..=b'9' => byte.saturating_sub(b'0'),
        b'a'..=b'f' => byte.saturating_sub(b'a').saturating_add(10),
        b'A'..=b'F' => byte.saturating_sub(b'A').saturating_add(10),
        _ => u8::MAX,
    }
}

#[test]
fn handshake_matches_shared_golden_and_roundtrips() {
    let golden = decode_hex(HANDSHAKE_GOLDEN_HEX);
    let expected = Handshake::fixed();

    assert_eq!(protocol_fingerprint_hex().len(), 64);
    assert_eq!(encode_handshake(&expected), Ok(golden.clone()));
    assert_eq!(decode_handshake(&golden), Ok(expected));
}

#[test]
fn read_only_market_quote_matches_shared_golden_and_roundtrips() {
    let golden = decode_hex(READ_ONLY_MARKET_QUOTE_GOLDEN_HEX);
    let expected = sample_read_only_market_quote();

    assert_eq!(encode_read_only_market_quote(&expected), Ok(golden.clone()));
    assert_eq!(decode_read_only_market_quote(&golden), Ok(expected));
}
