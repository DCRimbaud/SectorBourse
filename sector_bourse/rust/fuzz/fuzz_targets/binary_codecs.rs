//! 测试职责：对协议帧、单 key 快照、清单、飞行记录与事故记录的二进制解码执行覆盖引导 fuzz。
//! 边界：只消费内存字节并调用纯解码入口，不访问游戏、正式存档或外部服务。
//! 失败语义：校验器拒绝必须保持为结构化错误，不能升级为未受控 panic 或部分状态发布。
#![no_main]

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
