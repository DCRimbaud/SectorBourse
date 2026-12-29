//! 测试职责：对公司、资金、账本、订单、风险、产品和兼容状态域的 JSON 解码执行覆盖引导 fuzz。
//! 边界：只消费模糊输入并验证领域解码器，不访问游戏、正式存档或网络。
//! 失败语义：非法字段、重复键或哈希不一致必须失败关闭，不能发布半恢复对象。
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    sxb_codec_fuzz::exercise_domain_fuzz(data);
});
