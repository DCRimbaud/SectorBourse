#![no_main]
//! 对终止结算域的公开 JSON 快照解码入口执行覆盖引导 fuzz。

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    sxb_codec_fuzz::exercise_settlement_fuzz(data);
});
