/*
 * 职责：为既有公司生命周期快照生成只读目录别名迁移预览。
 * 边界：不修改账本、状态哈希或存档；独立市场和目录缺失只生成明确状态。
 * 失败语义：重复旧公司身份或空目录输入拒绝；映射顺序按旧公司 ID 稳定排序。
 */
package org.sectorbourse.contracts.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;

/** 旧公司身份到目录身份的不可变迁移预览。 */
public final class CompanyCatalogMigrationPlanV1 {
  /** 单个旧公司身份的迁移判断。 */
  public enum Status {
    MAPPED,
    INDEPENDENT_MARKET_UNCHANGED,
    ALREADY_CATALOG_BACKED,
    CATALOG_ENTRY_MISSING
  }

  /** 单条旧公司身份迁移证据。 */
  public static final class ItemV1 {
    private final String legacyCompanyId;
    private final Status status;
    private final Optional<CompanyCatalogAliasV1> alias;
    private final String legacyInstrumentId;
    private final String targetInstrumentId;

    private ItemV1(String legacyCompanyId, Status status, Optional<CompanyCatalogAliasV1> alias) {
      this.legacyCompanyId = Objects.requireNonNull(legacyCompanyId, "legacyCompanyId");
      this.status = Objects.requireNonNull(status, "status");
      this.alias = Objects.requireNonNull(alias, "alias");
      if ((status == Status.MAPPED) != alias.isPresent()) {
        throw new IllegalArgumentException("migration status and alias disagree");
      }
      this.legacyInstrumentId = EquityInstrumentIdentityV1.forCompanyId(legacyCompanyId);
      this.targetInstrumentId =
          EquityInstrumentIdentityV1.forCompanyId(
              alias.isPresent() ? alias.get().portableCompanyId() : legacyCompanyId);
    }

    public String legacyCompanyId() {
      return legacyCompanyId;
    }

    public Status status() {
      return status;
    }

    public Optional<CompanyCatalogAliasV1> alias() {
      return alias;
    }

    /** 返回旧公司身份对应的股票工具主键。 */
    public String legacyInstrumentId() {
      return legacyInstrumentId;
    }

    /** 返回当前预览决定的目标股票工具主键；未映射时保持旧值。 */
    public String targetInstrumentId() {
      return targetInstrumentId;
    }

    /** 判断该条预览是否要求交易主键重写。 */
    public boolean remapsInstrument() {
      return !legacyInstrumentId.equals(targetInstrumentId);
    }
  }

  private static final Comparator<ItemV1> ORDER = Comparator.comparing(ItemV1::legacyCompanyId);

  private final List<ItemV1> items;

  private CompanyCatalogMigrationPlanV1(List<ItemV1> items) {
    List<ItemV1> copied = new ArrayList<ItemV1>(items);
    Collections.sort(copied, ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).legacyCompanyId().equals(copied.get(index).legacyCompanyId())) {
        throw new IllegalArgumentException("duplicate legacy company identity");
      }
    }
    this.items = Collections.unmodifiableList(copied);
  }

  /** 为一批旧公司身份生成只读迁移预览。 */
  public static CompanyCatalogMigrationPlanV1 preview(
      List<CompanyIdentityV1> companies, CompanyCatalogV1 catalog) {
    Objects.requireNonNull(companies, "companies");
    Objects.requireNonNull(catalog, "catalog");
    List<ItemV1> items = new ArrayList<ItemV1>(companies.size());
    for (CompanyIdentityV1 identity : companies) {
      Objects.requireNonNull(identity, "identity");
      Optional<CompanyCatalogAliasV1> alias = CompanyCatalogAliasV1.resolve(identity, catalog);
      Status status;
      if (alias.isPresent()) {
        status = Status.MAPPED;
      } else if (identity.aggregationKind() == CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY) {
        status = Status.ALREADY_CATALOG_BACKED;
      } else if (identity.independentMarketId().isPresent()) {
        status = Status.INDEPENDENT_MARKET_UNCHANGED;
      } else {
        status = Status.CATALOG_ENTRY_MISSING;
      }
      items.add(new ItemV1(identity.companyId(), status, alias));
    }
    return new CompanyCatalogMigrationPlanV1(items);
  }

  public List<ItemV1> items() {
    return items;
  }

  public boolean hasMissingCatalogEntry() {
    for (ItemV1 item : items) {
      if (item.status() == Status.CATALOG_ENTRY_MISSING) {
        return true;
      }
    }
    return false;
  }
}
