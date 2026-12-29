//! 测试职责：对 sxb-application 的公开 JSON 快照解码入口执行覆盖引导 fuzz。
//! 边界：只消费模糊输入并验证失败关闭，不访问游戏、正式存档或网络。
//! 失败语义：panic、越界或非规范输入必须按公开解码契约拒绝，不能留下半状态。
#![no_main]

use libfuzzer_sys::fuzz_target;

fuzz_target!(|data: &[u8]| {
    sxb_codec_fuzz::exercise_application_fuzz(data);
});
