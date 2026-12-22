#![no_main]
//! 对协议帧、单 key 快照、manifest、flight recorder 与 incident 二进制解码执行覆盖引导 fuzz。

use libfuzzer_sys::fuzz_target;

fuzz_target!(
    init: {
        // FlatBuffers verifier 的 panic 会被生产边界捕获并转成严格拒绝，这里避免其被扩张成假崩溃。
        std::panic::set_hook(Box::new(|_| {}));
    },
    |data: &[u8]| {
        sxb_codec_fuzz::exercise_binary_fuzz(data);
    }
);
