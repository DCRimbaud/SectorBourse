//! 测试职责：对终止结算域的公开 JSON 快照解码入口执行覆盖引导 fuzz。
//! 边界：只消费模糊字节并验证纯解码边界，不读取游戏对象或正式存档。
//! 失败语义：任何畸形输入都必须返回失败结果，不得产生部分结算状态或越界访问。
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    sxb_codec_fuzz::exercise_settlement_fuzz(data);
});
