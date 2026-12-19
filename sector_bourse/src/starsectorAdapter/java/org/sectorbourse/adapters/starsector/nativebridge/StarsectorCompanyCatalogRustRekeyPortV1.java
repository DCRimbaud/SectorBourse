/*
 * 职责：把 Java Core 的公司目录重键请求端口适配到唯一 Rust DLL 的值型操作 56。
 * 边界：只转发严格 JSON，不解释持久化文档，不持有句柄或修改运行时。
 * 失败语义：ABI 不匹配、缓冲错误和原生失败诊断均由桥接层显式返回或抛出。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import org.sectorbourse.bootstrap.runtime.CompanyCatalogRustHistoryRekeyPortV1;

/** Sector Bourse 原生桥的公司目录 HISTORY 重键入适配器。 */
public final class StarsectorCompanyCatalogRustRekeyPortV1
    implements CompanyCatalogRustHistoryRekeyPortV1 {
  @Override
  public String rekeyCompanyCatalogHistory(String requestJson) {
    return SectorBourseNativeBridge.rekeyCompanyCatalogHistory(
        Objects.requireNonNull(requestJson, "requestJson"));
  }
}
