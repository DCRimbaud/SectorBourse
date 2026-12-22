# Rust Codec Fuzz

本目录提供生产 Rust 编解码入口的覆盖引导 fuzz 目标。目标只接收不可信输入，不访问游戏进程、正式存档或安装目录。

## 目标

- `application_json`：应用层 JSON 快照、日志、成交、报价、价格历史、公开事件和月报快照。
- `domain_json`：公司、分红、基金、账本、订单、持仓、产品、风险、旧状态域和保存尝试恢复。
- `settlement_json`：NPC 终止价格、计划、队列、批次、现金流和终止状态库。
- `binary_codecs`：FlatBuffers 协议帧、流帧、单 key 快照、manifest、flight recorder 与 incident 包。

每个 JSON 目标同时读取原始 UTF-8 输入，并从内建合法夹具派生截断、替换、插入和删除变异；`binary_codecs` 同样从内建合法协议与快照种子派生变异。因此空语料目录也能进入深层解析路径，后续可把 `fuzz/corpus/<target>/` 作为持久语料保留，但该目录不提交到仓库。

## 本地验证

在 `sector_bourse/rust` 目录执行：

```powershell
cargo test --locked -p sxb-codec-fuzz --tests
cargo check --locked -p sxb-codec-fuzz -p sector-bourse-fuzz
```

## 覆盖引导 Fuzz

`cargo-fuzz` 依赖 LLVM sanitizer 覆盖运行时，上游不支持原生 Windows MSVC；请在 Linux、macOS、WSL 或仓库的 Linux CI 中运行：

```bash
for target in application_json domain_json settlement_json binary_codecs; do
  mkdir -p "fuzz/corpus/$target"
  cargo +nightly fuzz run "$target" "fuzz/corpus/$target" \
    --sanitizer none --codegen-units 16 -- \
    -runs=4096 -max_len=65536 -timeout=10
done
```

仓库工作流 `Rust Codec Fuzz Smoke` 在拉取请求和手动触发时执行同一组目标并上传失败时的崩溃样本。
