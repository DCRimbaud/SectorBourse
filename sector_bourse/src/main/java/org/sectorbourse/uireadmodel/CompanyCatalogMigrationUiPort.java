/*
 * 职责：声明公司目录人工迁移入口的只读预览、确认输入与结果 DTO。
 * 边界：只暴露 UI 窄端口和不可变数据容器，不校验迁移计划、不计算计数或展示名称之外的业务结果。
 */
package org.sectorbourse.uireadmodel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** 公司目录人工迁移的窄 UI 端口。 */
public interface CompanyCatalogMigrationUiPort {
  /** 当前旧档是否需要迁移以及是否可执行。 */
  enum StateV1 {
    NONE,
    READY,
    BLOCKED,
    UNAVAILABLE
  }

  /** 阻断确认的稳定原因。 */
  enum BlockReasonV1 {
    NONE,
    CATALOG_ENTRY_MISSING,
    SEALED_ARCHIVE,
    UNSUPPORTED_SOURCE
  }

  /** 确认失败或运行时恢复的稳定结果类别。 */
  enum FailureV1 {
    NONE,
    NOT_PENDING,
    PLAN_CHANGED,
    CATALOG_ENTRY_MISSING,
    SEALED_ARCHIVE,
    UNSUPPORTED_SOURCE,
    RUNTIME_ACTIVE,
    SAVE_NOT_CONFIRMED,
    UNAVAILABLE,
    APPLY_FAILED,
    RUNTIME_NOT_RESTORED
  }

  /** 玩家可读的目标公司名称；不携带内部身份编号。 */
  final class TargetCompanyV1 {
    private final String chineseName;
    private final String englishName;
    private final String ticker;

    public TargetCompanyV1(String chineseName, String englishName, String ticker) {
      this.chineseName = Objects.requireNonNull(chineseName, "chineseName");
      this.englishName = Objects.requireNonNull(englishName, "englishName");
      this.ticker = Objects.requireNonNull(ticker, "ticker");
    }

    public String chineseName() {
      return chineseName;
    }

    public String englishName() {
      return englishName;
    }

    public String ticker() {
      return ticker;
    }

    /** 按宿主 locale 选择本地化显示名。 */
    public String displayName(String locale) {
      return locale != null && locale.toLowerCase(Locale.ROOT).startsWith("zh")
          ? chineseName
          : englishName;
    }
  }

  /** 一次只读迁移预览 DTO。 */
  final class PreviewV1 {
    private final StateV1 state;
    private final BlockReasonV1 blockReason;
    private final String confirmationToken;
    private final int totalCompanies;
    private final int mappedCompanies;
    private final int alreadyCatalogBackedCompanies;
    private final int independentMarketCompanies;
    private final int missingCatalogEntries;
    private final List<TargetCompanyV1> mappedTargets;

    public PreviewV1(
        StateV1 state,
        BlockReasonV1 blockReason,
        String confirmationToken,
        int totalCompanies,
        int mappedCompanies,
        int alreadyCatalogBackedCompanies,
        int independentMarketCompanies,
        int missingCatalogEntries,
        List<TargetCompanyV1> mappedTargets) {
      this.state = Objects.requireNonNull(state, "state");
      this.blockReason = Objects.requireNonNull(blockReason, "blockReason");
      this.confirmationToken = confirmationToken == null ? "" : confirmationToken;
      this.totalCompanies = totalCompanies;
      this.mappedCompanies = mappedCompanies;
      this.alreadyCatalogBackedCompanies = alreadyCatalogBackedCompanies;
      this.independentMarketCompanies = independentMarketCompanies;
      this.missingCatalogEntries = missingCatalogEntries;
      List<TargetCompanyV1> copied = new ArrayList<TargetCompanyV1>();
      if (mappedTargets != null) {
        for (TargetCompanyV1 target : mappedTargets) {
          copied.add(Objects.requireNonNull(target, "target"));
        }
      }
      this.mappedTargets = Collections.unmodifiableList(copied);
    }

    public StateV1 state() {
      return state;
    }

    public BlockReasonV1 blockReason() {
      return blockReason;
    }

    public String confirmationToken() {
      return confirmationToken;
    }

    public int totalCompanies() {
      return totalCompanies;
    }

    public int mappedCompanies() {
      return mappedCompanies;
    }

    public int alreadyCatalogBackedCompanies() {
      return alreadyCatalogBackedCompanies;
    }

    public int independentMarketCompanies() {
      return independentMarketCompanies;
    }

    public int missingCatalogEntries() {
      return missingCatalogEntries;
    }

    public List<TargetCompanyV1> mappedTargets() {
      return mappedTargets;
    }
  }

  /** 一次人工确认后的不可变结果 DTO。 */
  final class ResultV1 {
    private final boolean applied;
    private final boolean runtimeReady;
    private final FailureV1 failure;
    private final int migratedCompanies;
    private final int migratedInstruments;

    public ResultV1(
        boolean applied,
        boolean runtimeReady,
        FailureV1 failure,
        int migratedCompanies,
        int migratedInstruments) {
      this.applied = applied;
      this.runtimeReady = runtimeReady;
      this.failure = Objects.requireNonNull(failure, "failure");
      this.migratedCompanies = migratedCompanies;
      this.migratedInstruments = migratedInstruments;
    }

    public boolean applied() {
      return applied;
    }

    public boolean runtimeReady() {
      return runtimeReady;
    }

    public FailureV1 failure() {
      return failure;
    }

    public int migratedCompanies() {
      return migratedCompanies;
    }

    public int migratedInstruments() {
      return migratedInstruments;
    }
  }

  /** 读取当前旧档的迁移预览；locale 只影响展示名称。 */
  PreviewV1 preview(String locale);

  /** 确认当前预览令牌；任何变化都必须重新预览而不是继续写入。 */
  ResultV1 confirm(String confirmationToken);
}
