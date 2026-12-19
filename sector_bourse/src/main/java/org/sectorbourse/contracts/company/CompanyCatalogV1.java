/*
 * 职责：按稳定公司编号和势力商品类别索引运行时公司目录，并提供目录默认显示名。
 * 输入/输出：公司目录条目集合输出只读索引；查询输出唯一条目或空。
 * 边界：目录只保存候选和默认名称，不创建生命周期状态、市场、持仓或交易标的。
 * 失败语义：重复公司编号或重复势力类别键直接拒绝，避免加载顺序覆盖。
 * 最近修改：2026-12-07。
 */
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** 不可变的运行时公司目录索引。 */
public final class CompanyCatalogV1 {
  private final List<CompanyCatalogEntryV1> entries;
  private final Map<String, CompanyCatalogEntryV1> byCompanyId;
  private final Map<String, CompanyCatalogEntryV1> byFactionCategory;

  private CompanyCatalogV1(Collection<CompanyCatalogEntryV1> source) {
    List<CompanyCatalogEntryV1> copied = new ArrayList<CompanyCatalogEntryV1>(source);
    Map<String, CompanyCatalogEntryV1> companies =
        new LinkedHashMap<String, CompanyCatalogEntryV1>();
    Map<String, CompanyCatalogEntryV1> categories =
        new LinkedHashMap<String, CompanyCatalogEntryV1>();
    for (CompanyCatalogEntryV1 entry : copied) {
      Objects.requireNonNull(entry, "entry");
      putUnique(companies, entry.companyId(), entry, "companyId");
      putUnique(
          categories,
          categoryKey(entry.factionId(), entry.categoryId()),
          entry,
          "faction/category");
    }
    this.entries = Collections.unmodifiableList(copied);
    this.byCompanyId = Collections.unmodifiableMap(companies);
    this.byFactionCategory = Collections.unmodifiableMap(categories);
  }

  /** 从完整条目集合创建目录。 */
  public static CompanyCatalogV1 of(Collection<CompanyCatalogEntryV1> entries) {
    return new CompanyCatalogV1(Objects.requireNonNull(entries, "entries"));
  }

  /** 返回空目录。 */
  public static CompanyCatalogV1 empty() {
    return new CompanyCatalogV1(Collections.<CompanyCatalogEntryV1>emptyList());
  }

  public List<CompanyCatalogEntryV1> entries() {
    return entries;
  }

  public Optional<CompanyCatalogEntryV1> findByCompanyId(String companyId) {
    return Optional.ofNullable(byCompanyId.get(companyId));
  }

  public Optional<CompanyCatalogEntryV1> findByFactionCategory(
      String factionId, String categoryId) {
    return Optional.ofNullable(byFactionCategory.get(categoryKey(factionId, categoryId)));
  }

  /** 返回当前语言目录名称；未命中时返回调用方默认名。 */
  public String displayName(String factionId, String categoryId, String locale, String fallback) {
    Optional<CompanyCatalogEntryV1> entry = findByFactionCategory(factionId, categoryId);
    return entry.isPresent() ? entry.get().displayName(locale) : fallback;
  }

  private static String categoryKey(String factionId, String categoryId) {
    return normalize(factionId) + "|" + normalize(categoryId);
  }

  private static String normalize(String value) {
    return Objects.requireNonNull(value, "catalog key").trim().toLowerCase(Locale.ROOT);
  }

  private static void putUnique(
      Map<String, CompanyCatalogEntryV1> target,
      String key,
      CompanyCatalogEntryV1 entry,
      String field) {
    if (target.put(key, entry) != null) {
      throw new IllegalArgumentException("duplicate company catalog " + field + ": " + key);
    }
  }
}
