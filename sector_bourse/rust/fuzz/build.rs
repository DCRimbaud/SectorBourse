//! 为 Windows MSVC 下的 libFuzzer 二进制显式拉入静态库中的 `main`。

fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    if std::env::var("CARGO_CFG_TARGET_ENV").as_deref() != Ok("msvc") {
        return;
    }
    for binary in [
        "application_json",
        "domain_json",
        "settlement_json",
        "binary_codecs",
    ] {
        println!("cargo:rustc-link-arg-bin={binary}=/include:main");
    }
}
