/*
 * 职责：按稳定公司编号和势力商品类别索引运行时公司目录，并提供目录默认显示名。
 * 输入/输出：公司目录条目集合输出只读索引；查询输出唯一条目或空。
 * 边界：目录只保存候选和默认名称，不创建生命周期状态、市场、持仓或交易标的。
 * 失败语义：重复公司编号或重复势力类别键由 Rust ABI155 拒绝。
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
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 不可变的运行时公司目录索引。 */
public final class CompanyCatalogV1 {
  private final List<CompanyCatalogEntryV1> entries;
  private final Map<String, CompanyCatalogEntryV1> byCompanyId;
  private final Map<String, CompanyCatalogEntryV1> byFactionCategory;
  private final Map<String, CompanyCatalogEntryV1> byFactionCategoryStatic;
  private final Map<String, CompanyCatalogEntryV1> byFactionProfile;

  private CompanyCatalogV1(Collection<CompanyCatalogEntryV1> source) {
    List<CompanyCatalogEntryV1> copied = new ArrayList<CompanyCatalogEntryV1>(source);
    Map<String, CompanyCatalogEntryV1> companies =
        new LinkedHashMap<String, CompanyCatalogEntryV1>();
    Map<String, CompanyCatalogEntryV1> categories =
        new LinkedHashMap<String, CompanyCatalogEntryV1>();
    Map<String, CompanyCatalogEntryV1> staticCategories =
        new LinkedHashMap<String, CompanyCatalogEntryV1>();
    Map<String, CompanyCatalogEntryV1> profiles =
        new LinkedHashMap<String, CompanyCatalogEntryV1>();
    for (CompanyCatalogEntryV1 entry : copied) {
      Objects.requireNonNull(entry, "entry");
      companies.put(entry.companyId(), entry);
      String category = categoryKey(entry.factionId(), entry.categoryId());
      categories.putIfAbsent(category, entry);
      if (!entry.profileId().startsWith("company.sector.")) {
        staticCategories.putIfAbsent(category, entry);
      }
      profiles.put(profileKey(entry.factionId(), entry.profileId()), entry);
    }
    this.entries = Collections.unmodifiableList(copied);
    this.byCompanyId = Collections.unmodifiableMap(companies);
    this.byFactionCategory = Collections.unmodifiableMap(categories);
    this.byFactionCategoryStatic = Collections.unmodifiableMap(staticCategories);
    this.byFactionProfile = Collections.unmodifiableMap(profiles);
  }

  /** 通过 Rust ABI155 校验目录唯一性并映射规范化条目。 */
  public static CompanyCatalogV1 of(Collection<CompanyCatalogEntryV1> entries) {
    Objects.requireNonNull(entries, "entries");
    SxbCompanyEconomyEquityClosureContractCompanyCatalogRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyCatalogRequestV1T();
    SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[] encoded =
        new SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[entries.size()];
    int index = 0;
    for (CompanyCatalogEntryV1 entry : entries) {
      encoded[index++] = encodeEntry(Objects.requireNonNull(entry, "entry"));
    }
    payload.setEntries(encoded);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_CATALOG");
    request.setCompanyCatalog(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[] rows =
        result.getCatalogEntries();
    if (rows == null) {
      throw new IllegalStateException("company catalog projection is missing");
    }
    List<CompanyCatalogEntryV1> canonical = new ArrayList<CompanyCatalogEntryV1>(rows.length);
    for (SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T row : rows) {
      if (row == null) {
        throw new IllegalStateException("company catalog entry is missing");
      }
      CompanyCatalogEntryV1 mapped =
          new CompanyCatalogEntryV1(
              row.getCompanyId(),
              row.getProfileId(),
              row.getSourceModId(),
              row.getFactionId(),
              row.getCategoryId(),
              row.getChineseName(),
              row.getEnglishName(),
              row.getTicker(),
              row.getCatalogSource(),
              row.getRuntimeState());
      canonical.add(
          row.getDisplayNameOverride() == null
              ? mapped
              : mapped.withDisplayNameOverride(row.getDisplayNameOverride()));
    }
    return new CompanyCatalogV1(canonical);
  }

  /** 把单条目录条目编码为协议 wire 对象；只复制字段，校验仍由 Rust ABI155/162 负责。 */
  public static SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T encodeEntry(
      CompanyCatalogEntryV1 entry) {
    CompanyCatalogEntryV1 checked = Objects.requireNonNull(entry, "entry");
    SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T();
    target.setCompanyId(checked.companyId());
    target.setProfileId(checked.profileId());
    target.setSourceModId(checked.sourceModId());
    target.setFactionId(checked.factionId());
    target.setCategoryId(checked.categoryId());
    target.setChineseName(checked.chineseName());
    target.setEnglishName(checked.englishName());
    target.setTicker(checked.ticker());
    target.setCatalogSource(checked.catalogSource());
    target.setRuntimeState(checked.runtimeState());
    target.setDisplayNameOverride(checked.displayNameOverride().orElse(null));
    return target;
  }

  /** 把 Rust 已校验的 wire 条目数组解码为不可变目录；缺失条目立即失败。 */
  public static CompanyCatalogV1 fromWireEntries(
      SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T[] rows) {
    if (rows == null) {
      throw new IllegalStateException("company catalog entries are missing");
    }
    List<CompanyCatalogEntryV1> canonical = new ArrayList<CompanyCatalogEntryV1>(rows.length);
    for (SxbCompanyEconomyEquityClosureContractCompanyCatalogEntryV1T row : rows) {
      if (row == null) {
        throw new IllegalStateException("company catalog entry is missing");
      }
      CompanyCatalogEntryV1 mapped =
          new CompanyCatalogEntryV1(
              row.getCompanyId(),
              row.getProfileId(),
              row.getSourceModId(),
              row.getFactionId(),
              row.getCategoryId(),
              row.getChineseName(),
              row.getEnglishName(),
              row.getTicker(),
              row.getCatalogSource(),
              row.getRuntimeState());
      canonical.add(
          row.getDisplayNameOverride() == null
              ? mapped
              : mapped.withDisplayNameOverride(row.getDisplayNameOverride()));
    }
    return of(canonical);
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
    String key = categoryKey(factionId, categoryId);
    CompanyCatalogEntryV1 entry = byFactionCategoryStatic.get(key);
    return Optional.ofNullable(entry == null ? byFactionCategory.get(key) : entry);
  }

  /** 优先返回语义行业专属条目，缺失时才回退到静态宽类别条目。 */
  public Optional<CompanyCatalogEntryV1> findForSector(
      String factionId, String categoryId, String sectorId) {
    String profile = sectorProfileId(factionId, sectorId);
    CompanyCatalogEntryV1 exact = byFactionProfile.get(profileKey(factionId, profile));
    if (exact != null && exact.categoryId().equalsIgnoreCase(categoryId.trim())) {
      return Optional.of(exact);
    }
    return Optional.ofNullable(byFactionCategoryStatic.get(categoryKey(factionId, categoryId)));
  }

  /** 返回当前语言目录名称；未命中时返回调用方默认名。 */
  public String displayName(String factionId, String categoryId, String locale, String fallback) {
    Optional<CompanyCatalogEntryV1> entry = findByFactionCategory(factionId, categoryId);
    return entry.isPresent() ? entry.get().displayName(locale) : fallback;
  }

  private static String categoryKey(String factionId, String categoryId) {
    return normalizeLookupKey(factionId) + "|" + normalizeLookupKey(categoryId);
  }

  private static String profileKey(String factionId, String profileId) {
    return normalizeLookupKey(factionId) + "|" + normalizeLookupKey(profileId);
  }

  /** 与 Rust 目录身份规则保持一致的语义行业 profile。 */
  public static String sectorProfileId(String factionId, String sectorId) {
    return "company.sector." + sanitizeProfile(factionId) + "." + sanitizeProfile(sectorId);
  }

  private static String sanitizeProfile(String value) {
    String trimmed = Objects.requireNonNull(value, "profile component").trim();
    StringBuilder output = new StringBuilder();
    for (int index = 0; index < trimmed.length(); index++) {
      char ch = trimmed.charAt(index);
      if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) {
        output.append(Character.toLowerCase(ch));
      } else if (ch == '_' || ch == '-' || ch == ':' || ch == '.') {
        output.append(ch);
      } else {
        output.append('_');
      }
    }
    return output.length() == 0 ? "unknown" : output.toString();
  }

  // 仅构造宿主查询索引键；目录唯一性、字段校验与持久化规则由 Rust ABI155 负责。
  private static String normalizeLookupKey(String value) {
    return Objects.requireNonNull(value, "catalog key").trim().toLowerCase(Locale.ROOT);
  }
}
