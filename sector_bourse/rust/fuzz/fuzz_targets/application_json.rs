#![no_main]
//! 对 sxb-application 的公开 JSON 快照解码入口执行覆盖引导 fuzz。

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    sxb_codec_fuzz::exercise_application_fuzz(data);
});
