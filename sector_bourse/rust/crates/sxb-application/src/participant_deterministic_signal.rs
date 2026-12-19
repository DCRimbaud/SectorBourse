//! 参与者策略模型的确定性噪声信号。
//!
//! 职责：由策略哈希、标的、游戏日和 tick 派生三个稳定 ppm 噪声通道。
//! 边界：只执行纯哈希投影，不读取游戏、市场报价、账户或持久化状态。

use sha2::{Digest, Sha256};

const DOMAIN: &[u8] = b"PARTICIPANT_SIGNAL_V1";
const SIGNAL_RANGE_PPM: u64 = 200_001;
const SIGNAL_BIAS_PPM: i64 = 100_000;

/// 三个确定性参与者噪声通道，单位 ppm。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ParticipantChannelSignalsV1 {
    /// 零售噪声。
    pub retail_noise_ppm: i64,
    /// 机构噪声。
    pub institution_noise_ppm: i64,
    /// 注意力噪声。
    pub attention_noise_ppm: i64,
}

/// 从稳定策略与 tick 身份派生三个参与者噪声通道。
#[must_use]
pub fn participant_channel_signals(
    policy_hash: &str,
    instrument_id: &str,
    day_id: i64,
    tick: i64,
) -> ParticipantChannelSignalsV1 {
    let mut digest = Sha256::new();
    digest.update(DOMAIN);
    digest.update([0]);
    digest.update(policy_hash.as_bytes());
    digest.update([0]);
    digest.update(instrument_id.as_bytes());
    digest.update(day_id.to_be_bytes());
    digest.update(tick.to_be_bytes());
    let value = digest.finalize();
    let zero_channel = [0_u8; 7];
    let mut channels = value.chunks_exact(7);
    ParticipantChannelSignalsV1 {
        retail_noise_ppm: signal_from(channels.next().unwrap_or(&zero_channel)),
        institution_noise_ppm: signal_from(channels.next().unwrap_or(&zero_channel)),
        attention_noise_ppm: signal_from(channels.next().unwrap_or(&zero_channel)),
    }
}

fn signal_from(value: &[u8]) -> i64 {
    let mut octets = [0_u8; 8];
    octets[1..].copy_from_slice(&value[..7]);
    let unsigned = u64::from_be_bytes(octets);
    let remainder = unsigned.checked_rem(SIGNAL_RANGE_PPM).unwrap_or(0);
    i64::try_from(remainder)
        .unwrap_or(i64::MAX)
        .saturating_sub(SIGNAL_BIAS_PPM)
}

#[cfg(test)]
mod tests {
    use super::participant_channel_signals;

    #[test]
    fn matches_java_cross_language_vectors() {
        let first = participant_channel_signals(&"a".repeat(64), "eq.test", 12, 0);
        assert_eq!(63_873, first.retail_noise_ppm);
        assert_eq!(12_815, first.institution_noise_ppm);
        assert_eq!(55_566, first.attention_noise_ppm);

        let second = participant_channel_signals(&"b".repeat(64), "eq.alpha-beta", 42, 7);
        assert_eq!(-79_590, second.retail_noise_ppm);
        assert_eq!(-94_186, second.institution_noise_ppm);
        assert_eq!(1_395, second.attention_noise_ppm);
    }

    #[test]
    fn signed_negative_inputs_preserve_java_twos_complement_bytes() {
        let value = participant_channel_signals(&"c".repeat(64), "instrument", -1, -9);
        assert_eq!(87_900, value.retail_noise_ppm);
        assert_eq!(94_836, value.institution_noise_ppm);
        assert_eq!(27_389, value.attention_noise_ppm);
    }

    #[test]
    fn signals_are_bounded_and_repeatable() {
        let first = participant_channel_signals("policy", "eq.sample", 100, 0);
        let second = participant_channel_signals("policy", "eq.sample", 100, 0);
        assert_eq!(first, second);
        for signal in [
            first.retail_noise_ppm,
            first.institution_noise_ppm,
            first.attention_noise_ppm,
        ] {
            assert!((-100_000..=100_000).contains(&signal));
        }
    }
}
