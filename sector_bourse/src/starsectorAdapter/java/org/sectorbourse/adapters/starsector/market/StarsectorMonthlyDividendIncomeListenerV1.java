/*
 * 职责：在原版月度报告结算前，把 Rust 已领取月报域的模拟股息写入当前月报收入和支出。
 * 输入/输出：经济 tick 读取公开回调索引、宿主绝对月份与游戏日，由 Rust 判定月末归属、登记 claim 并返回投影。
 * 刷新契约：公开回调不暴露引擎固化的月迭代数；首个完整周期刷新每个 tick，观察到下月索引 0 后只刷新上一月最后索引，避免读取可变设置造成漏写。
 * 边界：不创建领取按钮、不写入 Rust 内部账本，也不凭空修改玩家现金；只有 Rust 返回 writeReport 才对原版月报执行幂等覆盖写。
 * 失败语义：缺少运行时、Rust 拒绝、域冲突或返回 DEFERRED 时均不写月报；REPLAYED 可用同一载荷安全重写，修复上次写入失败。
 * 生命周期：每个实例只响应创建时所属 Campaign 会话，换会话后旧实例的迟到回调直接返回。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.market;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.campaign.econ.MonthlyReport.FDNode;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI.TooltipCreator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.CompanyDisplayNameSettings;
import org.sectorbourse.adapters.starsector.ui.TerminalLocalization;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyDisplayNameOverridesV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskResultV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.MonthlyReportDividendClaimV1;
import org.sectorbourse.ui.localization.CompanyNameLocalePacksV1;

/** 把月度模拟股息写入原版月报的 EconomyTickListener。 */
public final class StarsectorMonthlyDividendIncomeListenerV1 implements EconomyTickListener {
  private static final Logger LOG =
      Global.getLogger(StarsectorMonthlyDividendIncomeListenerV1.class);
  static final String GROUP_KEY = "sector_bourse_monthly_dividends";
  private static final String GROUP_CUSTOM = "sector_bourse.monthly_dividends";
  private static final long FAILURE_LOG_INTERVAL_NANOS = 30_000_000_000L;

  private long lastFailureLogNanos = Long.MIN_VALUE;
  private final String ownerCampaignSessionId;
  private final ObservedMonthBoundaryV1 observedMonthBoundary = new ObservedMonthBoundaryV1();
  private final RefreshScheduleV1 refreshSchedule = new RefreshScheduleV1();

  /** 创建未绑定当前战役的监听器；宿主入口总是使用带会话身份的构造函数。 */
  public StarsectorMonthlyDividendIncomeListenerV1() {
    this("");
  }

  /** 创建只响应指定 Campaign 会话回调的监听器。 */
  public StarsectorMonthlyDividendIncomeListenerV1(String ownerCampaignSessionId) {
    this.ownerCampaignSessionId =
        Objects.requireNonNull(ownerCampaignSessionId, "ownerCampaignSessionId");
  }

  @Override
  public void reportEconomyTick(int iterIndex) {
    if (ownerCampaignSessionId == null
        || !ownerCampaignSessionId.equals(SectorBourseModPlugin.campaignSessionId())) {
      return;
    }
    try {
      if (Global.getSector() == null || Global.getSector().getClock() == null) {
        return;
      }
      CampaignClockAPI clock = Global.getSector().getClock();
      boolean monthBoundaryObserved =
          observedMonthBoundary.observe(clock.getCycle(), clock.getMonth());
      if (!refreshSchedule.shouldRefresh(iterIndex)) {
        return;
      }
      Optional<TradingRuntimeSessionV1> runtimeOptional =
          SectorBourseModPlugin.tradingRuntimeSessionIfBound();
      if (!runtimeOptional.isPresent() || runtimeOptional.get().isClosed()) {
        // 新生存档会先注册监听器、后完成钱包与 Rust 权威绑定；该窗口只跳过本轮，不能把正常延迟记成故障。
        return;
      }
      TradingRuntimeSessionV1 runtime = runtimeOptional.get();
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot =
          runtime.readSnapshot(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      Map<String, Long> signedPositions = signedPositions(snapshot);
      long gameDay = StarsectorCampaignTime.gameDay(clock);
      Optional<MonthlyReportDividendClaimV1> claimOptional =
          authoritativeReportClaim(
              runtime, gameDay, monthBoundaryObserved, signedPositions, cleanMarks(snapshot));
      if (!claimOptional.isPresent()) {
        return;
      }
      MonthlyReportDividendClaimV1 claim = claimOptional.get();
      writeToCurrentReport(runtime, claim);
      if (!claim.lines().isEmpty()) {
        LOG.info(
            "[SXB][DIVIDEND] Monthly report income prepared: incomeMinor="
                + claim.totalIncome().minorUnits()
                + " upkeepMinor="
                + claim.totalUpkeep().minorUnits()
                + " lines="
                + claim.lines().size());
      }
    } catch (RuntimeException | LinkageError failure) {
      logFailureThrottled(failure);
    }
  }

  /** 只在 Rust 返回 writeReport 时放行月报写入；DEFERRED、空结果和异常都 fail closed。 */
  static Optional<MonthlyReportDividendClaimV1> authoritativeReportClaim(
      TradingRuntimeSessionV1 runtime,
      long gameDay,
      boolean monthBoundaryObserved,
      Map<String, Long> signedPositions,
      Map<String, Price> cleanMarks) {
    Optional<MonthlyReportDividendClaimV1> claim =
        runtime.claimMonthlyReportDividendIncome(
            gameDay,
            monthBoundaryObserved,
            StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
            signedPositions,
            cleanMarks);
    if (!claim.isPresent() || !claim.get().writeReport()) {
      return Optional.empty();
    }
    return claim;
  }

  @Override
  public void reportEconomyMonthEnd() {
    // 月报节点必须在 CoreScript.reportEconomyMonthEnd 读取并结算当前报告前写入。
  }

  private static Map<String, Long> signedPositions(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot) {
    Map<String, Long> result = new TreeMap<String, Long>();
    Optional<StockRiskResultV1> riskResult = snapshot.riskResult();
    if (riskResult.isPresent() && riskResult.get().snapshot().isPresent()) {
      StockRiskSnapshotV1 risk = riskResult.get().snapshot().get();
      for (StockRiskPositionValuationV1 position : risk.positions()) {
        addSignedUnits(result, position.instrumentId(), position.signedUnits());
      }
      return result;
    }
    for (CashTradingAccountReadViewV1.LotV1 lot : snapshot.positionLots()) {
      addSignedUnits(result, lot.instrumentId(), lot.signedQuantityUnits());
    }
    return result;
  }

  private static void addSignedUnits(
      Map<String, Long> positions, String instrumentId, long signedUnits) {
    Long existing = positions.get(instrumentId);
    long total = existing == null ? signedUnits : Math.addExact(existing.longValue(), signedUnits);
    if (total == 0L) {
      positions.remove(instrumentId);
    } else {
      positions.put(instrumentId, Long.valueOf(total));
    }
  }

  private static Map<String, Price> cleanMarks(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot) {
    Map<String, Price> result = new TreeMap<String, Price>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : snapshot.markets().entrySet()) {
      result.put(entry.getKey(), entry.getValue().snapshot().cleanMark());
    }
    return result;
  }

  private static void writeToCurrentReport(
      TradingRuntimeSessionV1 runtime, MonthlyReportDividendClaimV1 claim) {
    MonthlyReport report = SharedData.getData().getCurrentReport();
    TerminalLocalization localization = TerminalLocalization.load();
    String locale = localization.requestedLocale();
    CompanyCatalogV1 catalog = CompanyCatalogSettings.load();
    CompanyDisplayNameOverridesV1 displayNameOverrides = CompanyDisplayNameSettings.load();
    List<ChildPresentation> children = new ArrayList<ChildPresentation>();
    for (MonthlyReportDividendClaimV1.IncomeLineV1 line : claim.lines()) {
      children.add(
          new ChildPresentation(
              line,
              companyDisplayName(
                  runtime, line.instrumentId(), locale, catalog, displayNameOverrides)));
    }
    FDNode group = replaceDividendAmounts(report, children);
    if (group == null) {
      return;
    }
    group.name = localization.text("sxb.ui.dividend.auto.group", "Sector Bourse dividends");
    group.icon = Global.getSettings().getSpriteName("income_report", "generic_income");
    group.custom = GROUP_CUSTOM;
    group.tooltipCreator =
        new TextTooltip(
            localization.text("sxb.ui.dividend.auto.tooltip", "Paid automatically each month."));
    for (ChildPresentation childPresentation : children) {
      MonthlyReportDividendClaimV1.IncomeLineV1 line = childPresentation.line;
      FDNode child = report.getNode(group, line.instrumentId());
      child.icon =
          Global.getSettings()
              .getSpriteName(
                  "income_report", line.payable() ? "generic_expense" : "generic_income");
    }
  }

  /** 仅把实际金额写入叶子节点；分组自身金额保持 0，避免原版 computeTotals 递归求和时重复计入。 */
  static FDNode replaceDividendAmounts(MonthlyReport report, List<ChildPresentation> children) {
    Objects.requireNonNull(report, "report");
    Objects.requireNonNull(children, "children");
    FDNode root = report.getRoot();
    if (children.isEmpty()) {
      root.getChildren().remove(GROUP_KEY);
      report.computeTotals();
      return null;
    }
    FDNode group = report.getNode(root, GROUP_KEY);
    group.getChildren().clear();
    group.income = 0f;
    group.upkeep = 0f;
    for (ChildPresentation childPresentation : children) {
      MonthlyReportDividendClaimV1.IncomeLineV1 line = childPresentation.line;
      FDNode child = report.getNode(group, line.instrumentId());
      child.name = childPresentation.displayName;
      child.custom = line.instrumentId();
      child.income = line.payable() ? 0f : credits(line.amount().minorUnits());
      child.upkeep = line.payable() ? credits(line.amount().minorUnits()) : 0f;
    }
    report.computeTotals();
    return group;
  }

  private static String companyDisplayName(
      TradingRuntimeSessionV1 runtime,
      String instrumentId,
      String locale,
      CompanyCatalogV1 catalog,
      CompanyDisplayNameOverridesV1 displayNameOverrides) {
    Optional<CompanyLifecycleStateV1> company = runtime.companyForInstrument(instrumentId);
    if (company.isPresent()) {
      String companyId = company.get().identity().companyId();
      Optional<CompanyCatalogEntryV1> entry = catalog.findByCompanyId(companyId);
      if (entry.isPresent()) {
        CompanyCatalogEntryV1 catalogEntry = entry.get();
        String baseName = catalogEntry.displayName(locale);
        if (!catalogEntry.displayNameOverride().isPresent()) {
          baseName =
              CompanyNameLocalePacksV1.resolve(
                  catalogEntry.companyId(),
                  locale,
                  catalogEntry.chineseName(),
                  catalogEntry.englishName());
        }
        String name = displayNameOverrides.resolve(companyId, locale, baseName);
        return name + " (" + catalogEntry.ticker() + ")";
      }
    }
    return TerminalLocalization.load().text("sxb.ui.dividend.auto.security", "Holding");
  }

  private static float credits(long minorUnits) {
    return minorUnits / (float) Money.MONEY_SCALE;
  }

  // 根据公开 tick 索引学习真实月末索引；首个完整周期每 tick 刷新，观察到下月 0 后只刷新上月最大索引。
  static final class RefreshScheduleV1 {
    private int learnedLastIteration = -1;
    private int maximumObservedIteration = Integer.MIN_VALUE;
    private boolean observedAny;

    RefreshScheduleV1() {}

    boolean shouldRefresh(int iterIndex) {
      if (iterIndex < 0) {
        return false;
      }
      if (learnedLastIteration >= 0) {
        return iterIndex == learnedLastIteration;
      }
      if (iterIndex == 0 && observedAny) {
        learnedLastIteration = maximumObservedIteration;
        return true;
      }
      observedAny = true;
      if (iterIndex > maximumObservedIteration) {
        maximumObservedIteration = iterIndex;
      }
      return true;
    }
  }

  /** 用宿主周期和月份共同识别月份切换，避免跨整年观察时丢失边界。 */
  static final class ObservedMonthBoundaryV1 {
    private boolean observed;
    private int lastCycle;
    private int lastMonth;

    ObservedMonthBoundaryV1() {}

    boolean observe(int cycle, int month) {
      if (!observed) {
        observed = true;
        lastCycle = cycle;
        lastMonth = month;
        return false;
      }
      boolean changed = cycle != lastCycle || month != lastMonth;
      lastCycle = cycle;
      lastMonth = month;
      return changed;
    }
  }

  private void logFailureThrottled(Throwable failure) {
    long now = System.nanoTime();
    if (lastFailureLogNanos != Long.MIN_VALUE
        && now - lastFailureLogNanos < FAILURE_LOG_INTERVAL_NANOS) {
      return;
    }
    lastFailureLogNanos = now;
    LOG.warn("[SXB][DIVIDEND] Monthly report dividend projection failed closed.", failure);
  }

  static final class ChildPresentation {
    private final MonthlyReportDividendClaimV1.IncomeLineV1 line;
    private final String displayName;

    ChildPresentation(MonthlyReportDividendClaimV1.IncomeLineV1 line, String displayName) {
      this.line = Objects.requireNonNull(line, "line");
      this.displayName = Objects.requireNonNull(displayName, "displayName");
    }
  }

  private static final class TextTooltip implements TooltipCreator {
    private final String text;

    private TextTooltip(String text) {
      this.text = Objects.requireNonNull(text, "text");
    }

    @Override
    public boolean isTooltipExpandable(Object tooltipParam) {
      return false;
    }

    @Override
    public float getTooltipWidth(Object tooltipParam) {
      return 450f;
    }

    @Override
    public void createTooltip(TooltipMakerAPI tooltip, boolean expanded, Object tooltipParam) {
      tooltip.addPara(text, 0f);
    }
  }
}
