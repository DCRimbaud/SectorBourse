/*
 * 职责：定义 Java Core 调用 Rust 公司目录 HISTORY 重键入入口的端口。
 * 边界：只传递严格 JSON 字符串；不暴露 JNI、DLL 或适配器类型。
 * 失败语义：原生层不可用、诊断错误或响应不合法时由实现抛出异常。
 */
package org.sectorbourse.bootstrap.runtime;

/** Java Core 到 Rust 公司目录 HISTORY 重键入入口的端口。 */
@FunctionalInterface
public interface CompanyCatalogRustHistoryRekeyPortV1 {
  /**
   * 以纯值方式重键公司目录 HISTORY。
   *
   * @param requestJson 严格 camelCase 请求 JSON
   * @return 原生重键入响应 JSON
   */
  String rekeyCompanyCatalogHistory(String requestJson);
}
