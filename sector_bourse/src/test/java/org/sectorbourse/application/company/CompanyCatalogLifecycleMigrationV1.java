/*
 * 职责：定义公司生命周期目录迁移的显式 Rust 端口与不可变结果 DTO。
 * 边界：不实现身份重写、哈希、序列化或解析；协议适配位于 Rust bridge codec。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.application.company;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.sectorbourse.contracts.company.CompanyCatalogMigrationPlanV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;

/** 公司生命周期目录迁移的显式 Rust 端口与结果值。 */
public final class CompanyCatalogLifecycleMigrationV1 {
  private CompanyCatalogLifecycleMigrationV1() {}

  /** 显式 Rust 公司生命周期迁移端口。 */
  @FunctionalInterface
  public interface PortV1 {
    /**
     * 按迁移计划把旧生命周期快照和跨 owner 映射交给 Rust 单源计算。
     *
     * @param source 旧完整生命周期快照
     * @param plan 与快照公司集合精确闭合的迁移计划
     * @return 闭合的新快照、重绑定映射与变更计数
     */
    ResultV1 migrate(CompanyLifecycleSnapshotV1 source, CompanyCatalogMigrationPlanV1 plan);
  }

  /** 公司生命周期迁移后的新快照与跨 owner 重绑定索引。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "Every returned map is an unmodifiable copy of a private TreeMap.")
  public static final class ResultV1 {
    private final CompanyLifecycleSnapshotV1 snapshot;
    private final Map<String, String> stateHashesByLegacyHash;
    private final Map<String, String> companyIdsByLegacyId;
    private final Map<String, String> eventHashesByLegacyHash;
    private final int changedCompanies;
    private final int changedStates;

    /**
     * 创建不可变迁移结果 DTO。
     *
     * @param snapshot 重建后的生命周期快照
     * @param stateHashesByLegacyHash 旧状态哈希到新状态哈希映射
     * @param companyIdsByLegacyId 旧公司编号到新公司编号映射
     * @param eventHashesByLegacyHash 旧事件哈希到新事件哈希映射
     * @param changedCompanies 公司编号变化数
     * @param changedStates 顶层状态重写数
     */
    public ResultV1(
        CompanyLifecycleSnapshotV1 snapshot,
        Map<String, String> stateHashesByLegacyHash,
        Map<String, String> companyIdsByLegacyId,
        Map<String, String> eventHashesByLegacyHash,
        int changedCompanies,
        int changedStates) {
      this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
      this.stateHashesByLegacyHash = copyMap(stateHashesByLegacyHash, "stateHashesByLegacyHash");
      this.companyIdsByLegacyId = copyMap(companyIdsByLegacyId, "companyIdsByLegacyId");
      this.eventHashesByLegacyHash = copyMap(eventHashesByLegacyHash, "eventHashesByLegacyHash");
      if (changedCompanies < 0 || changedStates < 0) {
        throw new IllegalArgumentException("lifecycle migration counts must be non-negative");
      }
      this.changedCompanies = changedCompanies;
      this.changedStates = changedStates;
    }

    /** 返回重建后的完整不可变生命周期快照。 */
    public CompanyLifecycleSnapshotV1 snapshot() {
      return snapshot;
    }

    /** 返回旧状态哈希到新状态哈希的只读完整映射。 */
    public Map<String, String> stateHashesByLegacyHash() {
      return stateHashesByLegacyHash;
    }

    /** 返回旧公司编号到新公司编号的只读完整映射。 */
    public Map<String, String> companyIdsByLegacyId() {
      return companyIdsByLegacyId;
    }

    /** 返回旧事件哈希到新事件哈希的只读完整映射。 */
    public Map<String, String> eventHashesByLegacyHash() {
      return eventHashesByLegacyHash;
    }

    /** 返回公司编号实际发生变化的顶层状态数。 */
    public int changedCompanies() {
      return changedCompanies;
    }

    /** 返回顶层状态发生重写的数量。 */
    public int changedStates() {
      return changedStates;
    }

    private static Map<String, String> copyMap(Map<String, String> source, String label) {
      Objects.requireNonNull(source, label);
      TreeMap<String, String> copied = new TreeMap<String, String>();
      for (Map.Entry<String, String> entry : source.entrySet()) {
        copied.put(
            Objects.requireNonNull(entry.getKey(), label),
            Objects.requireNonNull(entry.getValue(), label));
      }
      return Collections.unmodifiableMap(copied);
    }
  }
}
