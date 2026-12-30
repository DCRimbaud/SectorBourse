/*
 * 职责：提供唯一的实机完整验收动作，汇总运行时、行情、图表、布局、资源、预览、持久化、性能和手工清单。
 * 输入/输出：窄生产只读端口输入；输出真实游戏环境检查、单行摘要和 common 目录 JSON 报告。
 * 边界：不提交订单、不推进市场、不注资、不修改正式存档；手工视觉与交互项只标记 MANUAL。
 * 失败语义：任一自动检查失败或抛错都会形成 FAIL；报告写入失败不阻断终端，但会在摘要中标出。
 * 线程/生命周期：只在战役 UI 主线程执行；报告结果只属于当前终端工具实例，不跨战役保留。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.market.StarsectorPlayerMarketImpactProjectionV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.settings.LunaSettingsBridge;
import org.sectorbourse.adapters.starsector.settings.StockOnlyProductScopeV1;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.ui.TerminalAcceptanceReportV1.CheckStatusV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.diagnostics.RuntimePerformanceSamplerV1;
import org.sectorbourse.ui.MarketWatchColumnLayoutV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

/** 唯一测试入口：一次运行所有可自动化的实机环境检查，并列出不可自动代替的手工检查。 */
public final class StarsectorTerminalTestTools implements TerminalTestToolHost {
  public static final String SETTINGS_PATH = "data/config/sector_bourse/settings.json";
  public static final String TESTING_SECTION = "testing";
  public static final String ENABLED_KEY = "enabled";

  private static final String ACTION_FULL_ACCEPTANCE = "full-acceptance";
  private static final int SNAPSHOT_SAMPLES = 8;
  private static final int MAX_PRICE_HISTORY = 5_000;
  private static final Logger LOG = Global.getLogger(StarsectorTerminalTestTools.class);

  private String lastSummary = "";

  private final boolean enabled;
  private final Supplier<Optional<GameEconomySnapshot>> economyProvider;
  private final TradingSessionProvider runtimeProvider;
  private final TradingCommandProvider commandProvider;
  private final Supplier<PersistenceStatusSummaryV1> persistenceStatusProvider;
  private final TerminalLocalization localization;

  private StarsectorTerminalTestTools(
      boolean enabled,
      Supplier<Optional<GameEconomySnapshot>> economyProvider,
      TradingSessionProvider runtimeProvider,
      TradingCommandProvider commandProvider,
      Supplier<PersistenceStatusSummaryV1> persistenceStatusProvider,
      TerminalLocalization localization) {
    this.enabled = enabled;
    this.economyProvider = Objects.requireNonNull(economyProvider, "economyProvider");
    this.runtimeProvider = Objects.requireNonNull(runtimeProvider, "runtimeProvider");
    this.commandProvider = Objects.requireNonNull(commandProvider, "commandProvider");
    this.persistenceStatusProvider =
        Objects.requireNonNull(persistenceStatusProvider, "persistenceStatusProvider");
    this.localization = Objects.requireNonNull(localization, "localization");
  }

  /** 读取唯一测试开关并绑定只读生产端口。 */
  public static TerminalTestToolHost load(
      Supplier<Optional<GameEconomySnapshot>> economyProvider,
      TradingSessionProvider runtimeProvider,
      TradingCommandProvider commandProvider,
      Supplier<PersistenceStatusSummaryV1> persistenceStatusProvider,
      TerminalLocalization localization) {
    boolean enabled = false;
    try {
      JSONObject merged = LunaSettingsBridge.load(SETTINGS_PATH);
      JSONObject testing = merged.optJSONObject(TESTING_SECTION);
      enabled = testing != null && testing.optBoolean(ENABLED_KEY, false);
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][TEST] Test switch could not be read; keeping the unified runner disabled.");
    }
    return new StarsectorTerminalTestTools(
        enabled,
        economyProvider,
        runtimeProvider,
        commandProvider,
        persistenceStatusProvider,
        localization);
  }

  @Override
  public boolean enabled() {
    return enabled;
  }

  @Override
  public List<Action> actions() {
    return enabled
        ? Collections.singletonList(
            new Action(
                ACTION_FULL_ACCEPTANCE, "sxb.ui.test.full_acceptance", "TEST: run full acceptance"))
        : Collections.<Action>emptyList();
  }

  @Override
  public Optional<String> execute(String actionId) {
    if (!enabled || !ACTION_FULL_ACCEPTANCE.equals(actionId)) {
      return Optional.empty();
    }
    try {
      return Optional.of(runFullAcceptance());
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][TEST] Unified acceptance failed before producing a report.", failure);
      lastSummary =
          text(
              "sxb.ui.test.full_acceptance_failed",
              "FULL ACCEPTANCE FAIL | internal runner failure");
      return Optional.of(lastSummary);
    }
  }

  @Override
  public Optional<String> activeScenarioSummary() {
    String summary = lastSummary;
    return summary.isEmpty() ? Optional.<String>empty() : Optional.of(summary);
  }

  private String runFullAcceptance() {
    TerminalAcceptanceReportV1 report =
        new TerminalAcceptanceReportV1(UUID.randomUUID().toString());
    RuntimeProbe runtime = inspectRuntime(report);
    inspectEconomy(report);
    inspectMarketAndChart(report, runtime);
    inspectPreview(report, runtime);
    inspectPersistence(report);
    inspectLayout(report);
    inspectResourcesAndConfiguration(report);
    inspectPerformance(report, runtime);
    addManualChecklist(report);

    Optional<String> reportPath = report.write();
    String summary = report.summary();
    summary += reportPath.isPresent() ? " | report=" + reportPath.get() : " | report=write-failed";
    lastSummary = summary;
    LOG.info(
        "[SXB][TEST] unified acceptance summary=" + summary + "; checks=" + report.checks().size());
    for (TerminalAcceptanceReportV1.CheckV1 check : report.checks()) {
      if (check.status() == CheckStatusV1.FAIL) {
        LOG.warn("[SXB][TEST] " + check.compactText());
      }
    }
    return text("sxb.ui.test.full_acceptance_result", "FULL ACCEPTANCE %s", summary);
  }

  private RuntimeProbe inspectRuntime(TerminalAcceptanceReportV1 report) {
    Optional<? extends TradingRuntimeSessionV1> optional = runtimeProvider.read();
    if (!optional.isPresent()) {
      report.add("runtime", "authority", CheckStatusV1.FAIL, "no writable runtime");
      return null;
    }
    TradingRuntimeSessionV1 runtime = optional.get();
    if (runtime.isClosed()) {
      report.add("runtime", "authority", CheckStatusV1.FAIL, "runtime is closed");
      return null;
    }
    OptionalLong ledgerTick = runtime.ledgerTick();
    report.add(
        "runtime",
        "ledgerTick",
        ledgerTick.isPresent() ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
        ledgerTick.isPresent() ? Long.toString(ledgerTick.getAsLong()) : "unavailable");

    List<TradingRuntimeSessionV1.CommittedSnapshotV1> snapshots =
        new ArrayList<TradingRuntimeSessionV1.CommittedSnapshotV1>();
    List<Long> durations = new ArrayList<Long>();
    for (int index = 0; index < SNAPSHOT_SAMPLES; index++) {
      long started = System.nanoTime();
      try {
        snapshots.add(runtime.readSnapshot(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID));
        durations.add(Long.valueOf(System.nanoTime() - started));
      } catch (RuntimeException | LinkageError failure) {
        report.add(
            "runtime", "snapshot-" + index, CheckStatusV1.FAIL, failure.getClass().getSimpleName());
      }
    }
    if (snapshots.isEmpty()) {
      return null;
    }
    TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot = snapshots.get(snapshots.size() - 1);
    report.add(
        "runtime",
        "same-observation",
        CheckStatusV1.PASS,
        "generation="
            + snapshot.observation().generationId().value()
            + " markets="
            + snapshot.markets().size()
            + " cash="
            + snapshot.account().cash().minorUnits()
            + " positions="
            + snapshot.positionLots().size()
            + " orders="
            + snapshot.activeOrders().size()
            + " fills="
            + snapshot.account().recentFills().size()
            + " risk="
            + snapshot.riskResult().isPresent());

    try {
      WalletRecoverySnapshotV1 wallet = commandProvider.walletRecoverySnapshot();
      report.add(
          "wallet",
          "recovery-readable",
          wallet.available() ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
          wallet.available()
              ? "blockedAccounts=" + wallet.statuses().size()
              : wallet.diagnosticCode().orElse("unavailable"));
      report.add(
          "wallet",
          "normal-operations",
          wallet.normalWalletOperationsAllowed() ? CheckStatusV1.PASS : CheckStatusV1.MANUAL,
          "blocked-or-unavailable");
    } catch (RuntimeException | LinkageError failure) {
      report.add(
          "wallet", "recovery-readable", CheckStatusV1.FAIL, failure.getClass().getSimpleName());
    }

    if (ledgerTick.isPresent()) {
      long tick = ledgerTick.getAsLong();
      long currentDay = snapshot.primary().snapshot().dayId();
      boolean futureEvent = false;
      for (org.sectorbourse.contracts.runtime.AccountLedgerEventV1 event :
          snapshot.account().recentLedgerEvents()) {
        if (event.transactionTick() > tick || event.gameDay() > currentDay) {
          futureEvent = true;
          break;
        }
      }
      report.add(
          "wallet",
          "ledger-event-fence",
          futureEvent ? CheckStatusV1.FAIL : CheckStatusV1.PASS,
          "events=" + snapshot.account().recentLedgerEvents().size() + " ledgerTick=" + tick);
    }
    return new RuntimeProbe(runtime, snapshot, durations);
  }

  private void inspectEconomy(TerminalAcceptanceReportV1 report) {
    try {
      Optional<GameEconomySnapshot> economy = economyProvider.get();
      if (!economy.isPresent()) {
        report.add("economy", "snapshot", CheckStatusV1.FAIL, "unavailable");
        return;
      }
      GameEconomySnapshot value = economy.get();
      report.add(
          "economy",
          "snapshot",
          value.visibleMarketCount() > 0 ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
          "game="
              + value.identity().gameVersion()
              + " visibleMarkets="
              + value.visibleMarketCount()
              + " industries="
              + value.industryInstanceCount()
              + " sourceMods="
              + value.sourceModIds().size()
              + " failures="
              + (value.failedMarketCount()
                  + value.failedIndustryCount()
                  + value.failedCommodityCount()));
    } catch (RuntimeException | LinkageError failure) {
      report.add("economy", "snapshot", CheckStatusV1.FAIL, failure.getClass().getSimpleName());
    }
  }

  private void inspectMarketAndChart(TerminalAcceptanceReportV1 report, RuntimeProbe runtime) {
    if (runtime == null) {
      report.add("market", "quote", CheckStatusV1.FAIL, "runtime unavailable");
      return;
    }
    TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot = runtime.snapshot;
    Optional<FillStagedCommitMarketStateV1> optional = firstTradableMarket(snapshot);
    if (!optional.isPresent()) {
      report.add("market", "quote", CheckStatusV1.FAIL, "no tradable market");
      return;
    }
    FillStagedCommitMarketStateV1 market = optional.get();
    String instrumentId = market.snapshot().instrumentId();
    Price mark = market.snapshot().cleanMark();
    Price bid = market.snapshot().bid();
    Price ask = market.snapshot().ask();
    boolean coherent = bid.raw() <= mark.raw() && mark.raw() <= ask.raw();
    report.add(
        "market",
        "quote-coherence",
        coherent ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
        "instrument="
            + instrumentCode(instrumentId)
            + " mark="
            + mark.raw()
            + " bid="
            + bid.raw()
            + " ask="
            + ask.raw());
    long pressure = market.impactState().inventoryPressureBps().minorUnits();
    long projectedMove =
        StarsectorPlayerMarketImpactProjectionV1.INSTANCE.openPriceMoveBps(market.impactState());
    report.add(
        "market",
        "player-impact-chain",
        Math.abs(pressure) <= market.impactState().inventoryPressureCapBps().minorUnits()
            ? CheckStatusV1.PASS
            : CheckStatusV1.FAIL,
        "pressureRaw=" + pressure + " nextOpenBps=" + projectedMove);

    Optional<CompanyLifecycleStateV1> company = runtime.runtime.companyForInstrument(instrumentId);
    report.add(
        "company",
        "selected-metadata",
        company.isPresent() ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
        company.isPresent()
            ? "faction=" + instrumentCode(company.get().identity().factionId())
            : "missing");

    try {
      List<CommittedPriceSampleV1> samples =
          runtime.runtime.readPriceHistory(instrumentId, MAX_PRICE_HISTORY);
      boolean activityPresent = false;
      long uniquePrices = 0L;
      long prior = Long.MIN_VALUE;
      for (CommittedPriceSampleV1 sample : samples) {
        activityPresent |= sample.marketActivityVolumeUnits() > 0L;
        if (sample.price().raw() != prior) {
          uniquePrices++;
          prior = sample.price().raw();
        }
      }
      report.add(
          "chart",
          "history",
          samples.isEmpty() ? CheckStatusV1.FAIL : CheckStatusV1.PASS,
          "samples="
              + samples.size()
              + " uniquePrices="
              + uniquePrices
              + " activity="
              + activityPresent);
      if (!samples.isEmpty()) {
        List<PriceChartProjectedSeriesV1.SampleV1> chartSamples =
            new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(samples.size());
        for (CommittedPriceSampleV1 sample : samples) {
          chartSamples.add(
              new PriceChartProjectedSeriesV1.SampleV1(
                  sample.dayId(),
                  sample.tick(),
                  sample.price().raw(),
                  sample.marketActivityVolumeUnits(),
                  sample.sessionOpenRaw()));
        }
        int candles =
            PriceChartProjectedSeriesV1.project(
                    chartSamples, PriceChartPeriodV1.DAY, MAX_PRICE_HISTORY)
                .size();
        report.add(
            "chart",
            "day-projection",
            candles > 0 ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
            "candles=" + candles);
      }
      if (uniquePrices <= 1L && samples.size() >= 2) {
        report.add(
            "chart",
            "legacy-flat-history",
            CheckStatusV1.INFO,
            "flat samples=" + samples.size() + "; no artificial backfill");
      }
    } catch (RuntimeException | LinkageError failure) {
      report.add("chart", "history", CheckStatusV1.FAIL, failure.getClass().getSimpleName());
    }
  }

  private void inspectPreview(TerminalAcceptanceReportV1 report, RuntimeProbe runtime) {
    if (runtime == null) {
      report.add("orders", "preview", CheckStatusV1.FAIL, "runtime unavailable");
      return;
    }
    Optional<FillStagedCommitMarketStateV1> optional = firstTradableMarket(runtime.snapshot);
    if (!optional.isPresent()) {
      report.add("orders", "preview", CheckStatusV1.FAIL, "no tradable market");
      return;
    }
    FillStagedCommitMarketStateV1 market = optional.get();
    try {
      TerminalTradingSettingsV1 settings = TerminalTradingSettingsV1.defaults();
      long quantity = Math.max(1L, market.snapshot().lotSizeUnits().units());
      OrderSubmissionCommandV1 command =
          CashOrderTicketFactoryV1.create(
              StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
              market.snapshot().instrumentId(),
              runtime.snapshot.observation().generationId(),
              market.snapshot().tick(),
              market.snapshot().bid(),
              market.snapshot().ask(),
              CashOrderTicketFactoryV1.TicketType.MARKET_BUY,
              quantity,
              "acceptance-preview-" + UUID.randomUUID(),
              TimeInForce.GTC,
              settings);
      OptionalLong ledgerBefore = runtime.runtime.ledgerTick();
      int ordersBefore = runtime.snapshot.activeOrders().size();
      int fillsBefore = runtime.snapshot.account().recentFills().size();
      Optional<OrderPreviewV1> preview = commandProvider.preview(command);
      TradingRuntimeSessionV1.CommittedSnapshotV1 after =
          runtime.runtime.readSnapshot(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      boolean noMutation =
          runtime.runtime.ledgerTick().equals(ledgerBefore)
              && after.activeOrders().size() == ordersBefore
              && after.account().recentFills().size() == fillsBefore;
      report.add(
          "orders",
          "market-preview",
          preview.isPresent() && preview.get().available() && noMutation
              ? CheckStatusV1.PASS
              : CheckStatusV1.FAIL,
          preview.isPresent()
              ? "available="
                  + preview.get().available()
                  + " reservation="
                  + preview.get().reservation().isPresent()
                  + " noMutation="
                  + noMutation
              : "preview unavailable");
    } catch (RuntimeException | LinkageError failure) {
      report.add(
          "orders", "market-preview", CheckStatusV1.FAIL, failure.getClass().getSimpleName());
    }
  }

  private void inspectPersistence(TerminalAcceptanceReportV1 report) {
    try {
      PersistenceStatusSummaryV1 status = persistenceStatusProvider.get();
      if (status == null) {
        report.add("save", "status", CheckStatusV1.FAIL, "unavailable");
        return;
      }
      report.add(
          "save",
          "status",
          status.bound() && status.mapIdentityStable() ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
          "bound="
              + status.bound()
              + " stable="
              + status.mapIdentityStable()
              + " writeAllowed="
              + status.writeAllowed()
              + " state="
              + status.statusCode());
    } catch (RuntimeException | LinkageError failure) {
      report.add("save", "status", CheckStatusV1.FAIL, failure.getClass().getSimpleName());
    }
  }

  private void inspectLayout(TerminalAcceptanceReportV1 report) {
    float[][] viewports = {{1366f, 768f}, {1920f, 1080f}, {2560f, 1440f}};
    for (float[] viewport : viewports) {
      try {
        TradingWorkstationLayoutV1 layout =
            TradingWorkstationLayoutV1.resolve(
                viewport[0], viewport[1], false, true, true, viewport[0] >= 1440f);
        boolean valid = layoutIsDisjoint(layout);
        report.add(
            "layout",
            (int) viewport[0] + "x" + (int) viewport[1],
            valid ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
            "chart="
                + Math.round(layout.chart().width())
                + "x"
                + Math.round(layout.chart().height())
                + " ticket="
                + Math.round(layout.ticket().width()));
      } catch (RuntimeException | LinkageError failure) {
        report.add(
            "layout",
            (int) viewport[0] + "x" + (int) viewport[1],
            CheckStatusV1.FAIL,
            failure.getClass().getSimpleName());
      }
    }
    MarketWatchColumnLayoutV1.Layout columns = MarketWatchColumnLayoutV1.resolve(320f, 48f);
    report.add(
        "layout",
        "market-columns",
        columns.changeLeft() + columns.changeWidth() <= columns.contentWidth()
            ? CheckStatusV1.PASS
            : CheckStatusV1.FAIL,
        "name=" + Math.round(columns.nameWidth()) + " change=" + Math.round(columns.changeWidth()));
  }

  private void inspectResourcesAndConfiguration(TerminalAcceptanceReportV1 report) {
    try {
      boolean fontAvailable = StarsectorBitmapFontV1.prepare("default");
      report.add(
          "resources",
          "default-font",
          fontAvailable ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
          fontAvailable ? "loaded" : "missing");
    } catch (RuntimeException | LinkageError failure) {
      report.add(
          "resources", "default-font", CheckStatusV1.FAIL, failure.getClass().getSimpleName());
    }
    try {
      TerminalDisplaySettingsV1 display = StarsectorCreditAmountDisplaySettings.load();
      report.add(
          "configuration",
          "direction-colors",
          display.directionColorConvention() == PriceDirectionColorConvention.CHINESE
              ? CheckStatusV1.PASS
              : CheckStatusV1.INFO,
          display.directionColorConvention().name());
      report.add(
          "configuration",
          "stock-only",
          StockOnlyProductScopeV1.enabled() ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
          Boolean.toString(StockOnlyProductScopeV1.enabled()));
    } catch (RuntimeException | LinkageError failure) {
      report.add(
          "configuration", "display", CheckStatusV1.FAIL, failure.getClass().getSimpleName());
    }
  }

  private void inspectPerformance(TerminalAcceptanceReportV1 report, RuntimeProbe runtime) {
    report.add(
        "performance",
        "jvm-memory",
        CheckStatusV1.INFO,
        "maxMb="
            + Runtime.getRuntime().maxMemory() / (1024L * 1024L)
            + " usedMb="
            + (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
                / (1024L * 1024L));
    if (runtime != null && !runtime.durations.isEmpty()) {
      List<Long> sorted = new ArrayList<Long>(runtime.durations);
      Collections.sort(sorted);
      long p95 =
          sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * 0.95d) - 1));
      report.add(
          "performance",
          "snapshot-read",
          p95 <= 100_000_000L ? CheckStatusV1.PASS : CheckStatusV1.FAIL,
          "samples="
              + sorted.size()
              + " p95Ms="
              + String.format(Locale.ROOT, "%.3f", p95 / 1_000_000d));
    }
    RuntimePerformanceSamplerV1.SnapshotV1 telemetry = RuntimePerformanceTelemetryV1.snapshot();
    if (telemetry.frameSampleCount() > 0) {
      report.add(
          "performance",
          "terminal-frames",
          CheckStatusV1.INFO,
          "samples="
              + telemetry.frameSampleCount()
              + " avgFps="
              + String.format(Locale.ROOT, "%.1f", telemetry.averageFps())
              + " frameP50/95/99Ms="
              + nanosMs(telemetry.frameP50Nanos())
              + "/"
              + nanosMs(telemetry.frameP95Nanos())
              + "/"
              + nanosMs(telemetry.frameP99Nanos())
              + " renderP95/99Ms="
              + nanosMs(telemetry.renderP95Nanos())
              + "/"
              + nanosMs(telemetry.renderP99Nanos()));
    } else {
      report.add(
          "performance",
          "terminal-frames",
          CheckStatusV1.INFO,
          "no samples in this dialog session");
    }
    StringBuilder uiEvidence = new StringBuilder();
    for (RuntimePerformanceSamplerV1.UiStageSnapshotV1 stage : telemetry.uiStages()) {
      if (stage.sampleCount() <= 0) {
        continue;
      }
      if (uiEvidence.length() > 0) {
        uiEvidence.append("; ");
      }
      uiEvidence
          .append(stage.stage().code())
          .append(" samples=")
          .append(stage.sampleCount())
          .append(" p95/99Ms=")
          .append(nanosMs(stage.p95Nanos()))
          .append("/")
          .append(nanosMs(stage.p99Nanos()));
    }
    report.add(
        "performance",
        "ui-stages",
        CheckStatusV1.INFO,
        uiEvidence.length() == 0 ? "no samples in this dialog session" : uiEvidence.toString());
    StringBuilder jniEvidence = new StringBuilder();
    for (RuntimePerformanceSamplerV1.JniStageSnapshotV1 stage : telemetry.jniStages()) {
      if (stage.sampleCount() <= 0) {
        continue;
      }
      if (jniEvidence.length() > 0) {
        jniEvidence.append("; ");
      }
      jniEvidence
          .append(stage.stage().code())
          .append(" samples=")
          .append(stage.sampleCount())
          .append(" p95/99Ms=")
          .append(nanosMs(stage.p95Nanos()))
          .append("/")
          .append(nanosMs(stage.p99Nanos()));
    }
    report.add(
        "performance",
        "jni-stages",
        CheckStatusV1.INFO,
        jniEvidence.length() == 0 ? "no samples in this dialog session" : jniEvidence.toString());
    StringBuilder persistenceEvidence = new StringBuilder();
    for (RuntimePerformanceSamplerV1.PersistenceStageSnapshotV1 stage :
        telemetry.persistenceStages()) {
      if (stage.sampleCount() <= 0) {
        continue;
      }
      if (persistenceEvidence.length() > 0) {
        persistenceEvidence.append("; ");
      }
      persistenceEvidence
          .append(stage.stage().code())
          .append(" samples=")
          .append(stage.sampleCount())
          .append(" p95/99Ms=")
          .append(nanosMs(stage.p95Nanos()))
          .append("/")
          .append(nanosMs(stage.p99Nanos()));
    }
    report.add(
        "performance",
        "persistence-stages",
        CheckStatusV1.INFO,
        persistenceEvidence.length() == 0
            ? "no samples in this campaign process"
            : persistenceEvidence.toString());
    report.add(
        "performance",
        "gc-heap",
        CheckStatusV1.INFO,
        "gcCollections="
            + telemetry.gcCollections()
            + " gcTimeMs="
            + telemetry.gcTimeMillis()
            + " heapUsedMb="
            + String.format(Locale.ROOT, "%.1f", telemetry.heapUsedBytes() / (1024.0d * 1024.0d))
            + " heapCommittedMb="
            + String.format(
                Locale.ROOT, "%.1f", telemetry.heapCommittedBytes() / (1024.0d * 1024.0d)));
    report.add(
        "performance",
        "vram",
        CheckStatusV1.INFO,
        "external OS/GPU counter required; report=" + RuntimePerformanceTelemetryV1.PATH);
    report.add(
        "performance",
        "display",
        Display.isCreated() ? CheckStatusV1.PASS : CheckStatusV1.INFO,
        "resolution="
            + Display.getWidth()
            + "x"
            + Display.getHeight()
            + " scale="
            + String.format(Locale.ROOT, "%.3f", Global.getSettings().getScreenScaleMult())
            + " gl="
            + safeGlString(GL11.GL_VERSION));
  }

  private static String nanosMs(long nanos) {
    return nanos < 0L ? "unavailable" : String.format(Locale.ROOT, "%.3f", nanos / 1_000_000d);
  }

  private void addManualChecklist(TerminalAcceptanceReportV1 report) {
    addManual(report, "visual", "window-gaps-show-campaign");
    addManual(report, "visual", "no-double-text-or-overlap-current-resolution");
    addManual(report, "visual", "nonrectangular-gutters-and-ornaments-safe");
    addManual(report, "input", "all-visible-buttons-have-real-handlers");
    addManual(report, "input", "tab-space-enter-escape-focus-close");
    addManual(report, "input", "mouse-wheel-scroll-and-modal-external-click");
    addManual(report, "input", "chinese-ime-and-numeric-modal");
    addManual(report, "trading", "buy-sell-cash-margin-short-direct-submit");
    addManual(report, "trading", "limit-stop-partial-fill-cancel");
    addManual(report, "chart", "zoom-pan-latest-reset-crosshair-indicators");
    addManual(report, "account", "wallet-balance-after-deposit-and-withdraw");
    addManual(report, "save", "save-exit-restart-load-assets-once");
    addManual(report, "save", "terminal-authority-failure-logs-once-and-requires-reload");
    addManual(report, "performance", "wallet-checkpoint-does-not-stall-on-full-history");
    addManual(report, "performance", "fps-p50-p95-p99-gc-vram-during-open-tick-save-load");
    addManual(report, "performance", "jni-stage-p95-p99-during-open-tick-save-load");
    addManual(report, "performance", "persistence-save-load-wallet-p95-p99");
  }

  private static void addManual(TerminalAcceptanceReportV1 report, String category, String name) {
    report.add(category, name, CheckStatusV1.MANUAL, "requires player observation");
  }

  private static Optional<FillStagedCommitMarketStateV1> firstTradableMarket(
      TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot) {
    List<FillStagedCommitMarketStateV1> markets =
        new ArrayList<FillStagedCommitMarketStateV1>(snapshot.markets().values());
    Collections.sort(markets, Comparator.comparing(value -> value.snapshot().instrumentId()));
    for (FillStagedCommitMarketStateV1 market : markets) {
      if (market.instrumentStatus() == InstrumentStatus.ACTIVE
          && market.availability() == InstrumentAvailability.TRADABLE
          && market.snapshot().bid().raw() > 0L
          && market.snapshot().ask().raw() >= market.snapshot().bid().raw()) {
        return Optional.of(market);
      }
    }
    return Optional.empty();
  }

  private static boolean layoutIsDisjoint(TradingWorkstationLayoutV1 layout) {
    TradingWorkstationLayoutV1.Bounds[] values = {
      layout.header(),
      layout.navigation(),
      layout.marketWatch(),
      layout.quote(),
      layout.chart(),
      layout.ticket()
    };
    for (int left = 0; left < values.length; left++) {
      if (values[left].width() < 0f || values[left].height() < 0f) {
        return false;
      }
      for (int right = left + 1; right < values.length; right++) {
        if (overlap(values[left], values[right])) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean overlap(
      TradingWorkstationLayoutV1.Bounds left, TradingWorkstationLayoutV1.Bounds right) {
    if (left.width() <= 0f || left.height() <= 0f || right.width() <= 0f || right.height() <= 0f) {
      return false;
    }
    return left.x() < right.right()
        && right.x() < left.right()
        && left.y() < right.bottom()
        && right.y() < left.bottom();
  }

  private static String instrumentCode(String value) {
    String source = value == null ? "" : value;
    return source.length() <= 24 ? source : source.substring(0, 21) + "...";
  }

  private static String safeGlString(int name) {
    try {
      String value = GL11.glGetString(name);
      return value == null ? "unknown" : instrumentCode(value);
    } catch (RuntimeException | LinkageError failure) {
      return "unavailable";
    }
  }

  private String text(String key, String fallback, Object... args) {
    String template = localization.text(key, fallback);
    return args.length == 0 ? template : String.format(Locale.ROOT, template, args);
  }

  private static final class RuntimeProbe {
    private final TradingRuntimeSessionV1 runtime;
    private final TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot;
    private final List<Long> durations;

    private RuntimeProbe(
        TradingRuntimeSessionV1 runtime,
        TradingRuntimeSessionV1.CommittedSnapshotV1 snapshot,
        List<Long> durations) {
      this.runtime = runtime;
      this.snapshot = snapshot;
      this.durations = Collections.unmodifiableList(new ArrayList<Long>(durations));
    }
  }
}
