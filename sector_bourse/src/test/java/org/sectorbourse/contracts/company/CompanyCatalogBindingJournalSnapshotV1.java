/*
 * 职责：保存按旧公司键稳定排序、冲突 fail-closed 的 portable catalog 绑定集合。
 * 边界：只保存兼容别名，不读取目录运行状态，不替换工具身份或账本主键。
 * 失败语义：同一旧公司键映射到不同 portable 编号时整份快照拒绝构造。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** 公司目录兼容绑定的不可变快照。 */
public final class CompanyCatalogBindingJournalSnapshotV1 {
  private static final Comparator<CompanyCatalogBindingV1> ORDER =
      Comparator.comparing(CompanyCatalogBindingV1::legacyCompanyId);

  private final List<CompanyCatalogBindingV1> bindings;

  /** 创建空绑定快照。 */
  public CompanyCatalogBindingJournalSnapshotV1() {
    this.bindings = Collections.emptyList();
  }

  /** 创建经过排序和冲突校验的绑定快照。 */
  public CompanyCatalogBindingJournalSnapshotV1(Collection<CompanyCatalogBindingV1> source) {
    Objects.requireNonNull(source, "source");
    Map<String, CompanyCatalogBindingV1> byLegacy = new TreeMap<String, CompanyCatalogBindingV1>();
    for (CompanyCatalogBindingV1 value : source) {
      CompanyCatalogBindingV1 binding = Objects.requireNonNull(value, "binding");
      CompanyCatalogBindingV1 previous = byLegacy.put(binding.legacyCompanyId(), binding);
      if (previous != null && !previous.equals(binding)) {
        throw new IllegalArgumentException("legacy company has conflicting catalog bindings");
      }
    }
    List<CompanyCatalogBindingV1> ordered =
        new ArrayList<CompanyCatalogBindingV1>(byLegacy.values());
    Collections.sort(ordered, ORDER);
    this.bindings = Collections.unmodifiableList(ordered);
  }

  /** 从目录和旧公司身份集合派生 consortium 绑定；独立公司保持原市场身份。 */
  public static CompanyCatalogBindingJournalSnapshotV1 derive(
      CompanyCatalogV1 catalog, Collection<CompanyIdentityV1> identities) {
    Objects.requireNonNull(catalog, "catalog");
    Objects.requireNonNull(identities, "identities");
    List<CompanyCatalogBindingV1> values = new ArrayList<CompanyCatalogBindingV1>();
    for (CompanyIdentityV1 identity : identities) {
      CompanyCatalogAliasV1.resolve(Objects.requireNonNull(identity, "identity"), catalog)
          .ifPresent(
              alias ->
                  values.add(
                      new CompanyCatalogBindingV1(
                          alias.legacyCompanyId(), alias.portableCompanyId())));
    }
    return new CompanyCatalogBindingJournalSnapshotV1(values);
  }

  public List<CompanyCatalogBindingV1> bindings() {
    return Collections.unmodifiableList(new ArrayList<CompanyCatalogBindingV1>(bindings));
  }

  public boolean isEmpty() {
    return bindings.isEmpty();
  }

  public Optional<String> portableCompanyId(String legacyCompanyId) {
    for (CompanyCatalogBindingV1 binding : bindings) {
      if (binding.legacyCompanyId().equals(legacyCompanyId)) {
        return Optional.of(binding.portableCompanyId());
      }
    }
    return Optional.empty();
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof CompanyCatalogBindingJournalSnapshotV1
            && bindings.equals(((CompanyCatalogBindingJournalSnapshotV1) other).bindings);
  }

  @Override
  public int hashCode() {
    return bindings.hashCode();
  }
}
