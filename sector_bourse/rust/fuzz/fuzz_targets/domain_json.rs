#![no_main]
//! 对公司、资金、账本、订单、风险、产品和旧状态域 JSON 解码执行覆盖引导 fuzz。

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    sxb_codec_fuzz::exercise_domain_fuzz(data);
});
