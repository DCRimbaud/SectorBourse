/*
 * 职责：把公司目录 HISTORY 重键与生命周期迁移端口适配到唯一 Rust DLL 的值型操作 56/110。
 * 边界：只转发严格 JSON 与 DTO codec，不实现业务公式、不持有句柄或修改运行时。
 * 失败语义：ABI 不匹配、缓冲错误和原生失败诊断均由桥接层或严格响应解析显式抛出。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Objects;
import org.sectorbourse.adapters.persistence.memory.CompanyCatalogRustHistoryRekeyCodecV1;
import org.sectorbourse.application.company.CompanyCatalogLifecycleMigrationV1;
import org.sectorbourse.bootstrap.runtime.CompanyCatalogRustHistoryRekeyPortV1;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;

/** Sector Bourse 原生桥的公司目录 HISTORY 与生命周期迁移适配器。 */
public final class StarsectorCompanyCatalogRustRekeyPortV1
    implements CompanyCatalogRustHistoryRekeyPortV1, CompanyCatalogLifecycleMigrationV1.PortV1 {
  private final CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort =
      CompanyCatalogRustHistoryRekeyCodecV1.lifecycleMigrationPort(
          SectorBourseNativeBridge::migrateCompanyCatalogLifecycle);

  @Override
  public String rekeyCompanyCatalogHistory(String requestJson) {
    return SectorBourseNativeBridge.rekeyCompanyCatalogHistory(
        Objects.requireNonNull(requestJson, "requestJson"));
  }

  @Override
  public CompanyCatalogLifecycleMigrationV1.ResultV1 migrate(
      CompanyLifecycleSnapshotV1 source, CompanyCatalogMigrationPlanV1 plan) {
    return lifecycleMigrationPort.migrate(source, plan);
  }
}
