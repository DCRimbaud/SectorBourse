/*
 * 职责：在开发者模式下把已提交市场、流动性和参与者上下文写成离线数据集。
 * 边界：只读运行时快照，写 common 数据集目录，不修改市场、账户、订单、存档或 Rust authority。
 * 失败语义：采集失败只写一次诊断，不阻断市场时钟；默认关闭，普通游玩不产生文件。
 * 配置边界：不提供独立 dataset 开关，唯一开关是 `display.developerMode`。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.telemetry;

import com.fs.starfarer.api.Global;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.bootstrap.runtime.CommittedMarketViewSnapshotV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;

/** 只读、开发者专用的市场数据集记录器。 */
public final class MarketDatasetRecorderV1 {
  /** 数据集根目录。 */
  public static final String ROOT_PATH = "sector_bourse/datasets/market-dataset-v1";

  /** 数据集 schema。 */
  public static final String DATASET_ID = "market-dataset-v1";

  /** 每代数据集说明文件。 */
  public static final String MANIFEST_PATH = ROOT_PATH + "/dataset.json";

  private static final MarketDatasetRecorderV1 INSTANCE = new MarketDatasetRecorderV1();

  private String lastRecordedKey;
  private boolean failureReported;

  private MarketDatasetRecorderV1() {}

  /**
   * 在 Java 市场 tick 已提交后尝试记录一份日频观察。
   *
   * <p>方法内部吞掉采集异常，因为采集不能影响市场时钟或交易权威。只有开发者模式开启时才读取 市场视图和写文件。
   *
   * @param runtime 当前已提交的 Java 市场运行时
   */
  public static void recordAfterMarketAdvance(CoreSessionRuntime runtime) {
    INSTANCE.record(runtime);
  }

  private synchronized void record(CoreSessionRuntime runtime) {
    if (!SectorBourseDiagnosticLog.developerMode() || runtime == null) {
      return;
    }
    try {
      CommittedMarketViewSnapshotV1 view = runtime.readCommittedMarketView(2);
      String generation = view.quotes().identity().generationId().value();
      long day = view.primary().snapshot().dayId();
      long tick = view.primary().snapshot().tick();
      String key = generation + "/" + day + "/" + tick;
      if (key.equals(lastRecordedKey)) {
        return;
      }
      ensureManifest();
      JSONObject document = buildDocument(view, generation, day, tick);
      String path =
          ROOT_PATH + "/observations-" + safeToken(generation) + "-" + day + "-" + tick + ".json";
      Global.getSettings().writeTextFileToCommon(path, document.toString(2));
      lastRecordedKey = key;
      failureReported = false;
      SectorBourseDiagnosticLog.developer(
          Global.getLogger(MarketDatasetRecorderV1.class),
          "SXB-DEV-DATASET",
          "wrote " + path + " records=" + document.getJSONArray("records").length());
    } catch (IOException | JSONException | RuntimeException | LinkageError failure) {
      if (!failureReported) {
        failureReported = true;
        SectorBourseDiagnosticLog.warn(
            Global.getLogger(MarketDatasetRecorderV1.class),
            "SXB-DATASET-WRITE",
            "market dataset",
            failure);
      }
    }
  }

  private static JSONObject buildDocument(
      CommittedMarketViewSnapshotV1 view, String generation, long day, long tick)
      throws JSONException {
    JSONObject root = new JSONObject();
    root.put("schemaVersion", 1);
    root.put("dataset", DATASET_ID);
    root.put("recordedAt", Instant.now().toString());
    root.put("generationId", generation);
    root.put("dayId", day);
    root.put("tick", tick);
    JSONArray records = new JSONArray();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : view.markets().entrySet()) {
      String instrumentId = entry.getKey();
      records.put(
          buildMarketRecord(
              instrumentId,
              entry.getValue(),
              previousMark(view, instrumentId),
              view.recentCleanMarks().get(instrumentId)));
    }
    root.put("records", records);
    return root;
  }

  static JSONObject buildMarketRecord(
      String instrumentId,
      FillStagedCommitMarketStateV1 state,
      long previousCleanMarkRaw,
      List<Price> recentCleanMarks)
      throws JSONException {
    LiquiditySnapshot snapshot = state.snapshot();
    LiquidityDayState dayState = state.dayState();
    JSONObject record = new JSONObject();
    record.put("instrumentId", instrumentId);
    record.put("generationId", snapshot.generationId());
    record.put("dayId", snapshot.dayId());
    record.put("tick", snapshot.tick());
    record.put("snapshotHash", snapshot.snapshotHash());
    record.put("dayStateHash", dayState.liquidityDayStateHash());
    record.put("impactStateHash", snapshot.impactStateHash());
    record.put("stateVersion", snapshot.stateVersion());
    record.put("cleanMarkRaw", snapshot.cleanMark().raw());
    record.put("bidRaw", snapshot.bid().raw());
    record.put("askRaw", snapshot.ask().raw());
    record.put("spreadBps", snapshot.spreadBps().minorUnits());
    record.put("effectiveSpreadBps", snapshot.effectiveSpreadBps().minorUnits());
    record.put("lotSizeUnits", snapshot.lotSizeUnits().units());
    record.put("baseVolumeAtOpenUnits", snapshot.baseVolumeAtOpen().units());
    record.put("tickBudgetUnits", snapshot.tickBudget().units());
    record.put("dailyPlayerBudgetUnits", snapshot.dailyPlayerBudget().units());
    record.put("dailyPlayerConsumedUnits", snapshot.dailyPlayerConsumed().units());
    record.put("permanentImpactBps", snapshot.permanentImpact().minorUnits());
    record.put("inventoryPressureBps", snapshot.inventoryPressureBps().minorUnits());
    record.put("inventoryPressureCapBps", snapshot.inventoryPressureCapBps().minorUnits());
    record.put("instrumentStatus", state.instrumentStatus().name());
    record.put("availability", state.availability().name());
    record.put("participantOpenInputId", snapshot.participantOpenInputId());
    record.put("participantLiquidityInputId", snapshot.participantLiquidityInputId());
    record.put("previousCleanMarkRaw", previousCleanMarkRaw);
    record.put("recentCleanMarks", recentMarks(recentCleanMarks));
    if (state.participantContext().isPresent()) {
      record.put("participant", buildParticipant(state.participantContext().get()));
    }
    return record;
  }

  private static JSONObject buildParticipant(ParticipantMarketContextV1 context)
      throws JSONException {
    JSONObject participant = new JSONObject();
    participant.put("contextHash", context.contextHash());
    participant.put("openInputId", context.openInput().inputId());
    participant.put("seed", context.openInput().seed());
    participant.put("instrumentSpecHash", context.openInput().instrumentSpecHash());
    participant.put("configHash", context.openInput().configHash());
    participant.put(
        "previousDaySummaryHash", context.openInput().previousDaySummaryHash().orElse(""));
    participant.put("participantStateHash", context.openInput().participantStateHash());
    participant.put("participantPolicyVersion", context.flowPolicy().participantPolicyVersion());
    participant.put("participantModelVersion", context.flowState().participantModelVersion());
    participant.put("flowStateHash", context.flowState().stateHash());
    participant.put("flowPolicyHash", context.flowPolicy().policyHash());
    participant.put("retailAttentionPpm", context.flowState().retailAttentionPpm().ppm());
    participant.put("retailSentimentPpm", context.flowState().retailSentimentPpm().ppm());
    participant.put(
        "institutionValuationGapPpm", context.flowState().institutionValuationGapPpm().ppm());
    participant.put(
        "institutionTargetExposurePpm", context.flowState().institutionTargetExposurePpm().ppm());
    participant.put(
        "institutionRebalanceRatePpm", context.flowState().institutionRebalanceRatePpm().ppm());
    participant.put("factionBudgetUnits", context.flowState().factionBudgetUnits().units());
    participant.put(
        "factionStrategicTargetPpm", context.flowState().factionStrategicTargetPpm().ppm());
    participant.put(
        "factionStrategicPressureBps",
        context.flowState().factionStrategicPressureBps().minorUnits());
    participant.put("externalSavingsRatePpm", context.flowState().externalSavingsRatePpm().ppm());
    participant.put(
        "externalWithdrawalRatePpm", context.flowState().externalWithdrawalRatePpm().ppm());
    participant.put("retailActivityDeltaPpm", context.openInput().retailActivityDeltaPpm().ppm());
    participant.put(
        "institutionActivityDeltaPpm", context.openInput().institutionActivityDeltaPpm().ppm());
    participant.put("factionActivityDeltaPpm", context.openInput().factionActivityDeltaPpm().ppm());
    participant.put("retailParticipationPpm", context.openInput().retailParticipationPpm().ppm());
    participant.put(
        "institutionParticipationPpm", context.openInput().institutionParticipationPpm().ppm());
    participant.put("factionParticipationPpm", context.openInput().factionParticipationPpm().ppm());
    participant.put(
        "externalFlowPressureBps", context.openInput().externalFlowPressureBps().minorUnits());
    participant.put("attentionPpm", context.openInput().attentionPpm().ppm());
    participant.put("liquidityStressPpm", context.openInput().liquidityStressPpm().ppm());
    participant.put("borrowSupplyHintUnits", context.openInput().borrowSupplyHintUnits().units());
    participant.put("dataQuality", context.openInput().dataQuality().name());
    JSONArray signals = new JSONArray();
    for (PublicMarketSignalV1 signal : context.sourceSignals()) {
      signals.put(buildSignal(signal));
    }
    participant.put("sourceSignals", signals);
    return participant;
  }

  private static JSONObject buildSignal(PublicMarketSignalV1 signal) throws JSONException {
    JSONObject value = new JSONObject();
    value.put("kind", signal.kind().name());
    value.put("sourceId", signal.sourceId());
    value.put("sourceHash", signal.sourceHash());
    value.put("sourceDay", signal.sourceDay());
    value.put("marketId", signal.marketId());
    value.put("factionId", signal.factionId());
    value.put("relatedCommodityId", signal.relatedCommodityId().orElse(""));
    value.put("attentionDeltaPpm", signal.attentionDeltaPpm().ppm());
    value.put("pressureDeltaBps", signal.pressureDeltaBps().minorUnits());
    // 保留 v1 历史键以兼容既有离线数据读取；实际语义始终是来源贡献权重。
    value.put("confidencePpm", signal.sourceWeightPpm().ppm());
    value.put("sourceWeightPpm", signal.sourceWeightPpm().ppm());
    value.put("effectivePressureDeltaBps", signal.effectivePressureDeltaBps().minorUnits());
    value.put("expiresAfterDays", signal.expiresAfterDays());
    return value;
  }

  private static long previousMark(CommittedMarketViewSnapshotV1 view, String instrumentId) {
    Optional<Price> value = Optional.ofNullable(view.previousCleanMarks().get(instrumentId));
    return value.map(Price::raw).orElse(Long.MIN_VALUE);
  }

  private static JSONArray recentMarks(List<Price> marks) {
    JSONArray values = new JSONArray();
    if (marks != null) {
      for (Price mark : marks) {
        values.put(mark.raw());
      }
    }
    return values;
  }

  private static void ensureManifest() throws IOException, JSONException {
    if (Global.getSettings().fileExistsInCommon(MANIFEST_PATH)) {
      return;
    }
    JSONObject manifest = new JSONObject();
    manifest.put("schemaVersion", 1);
    manifest.put("dataset", DATASET_ID);
    manifest.put("createdAt", Instant.now().toString());
    manifest.put("format", "one JSON document per committed generation/day/tick");
    manifest.put("records", "one market observation per instrument");
    Global.getSettings().writeTextFileToCommon(MANIFEST_PATH, manifest.toString(2));
  }

  private static String safeToken(String value) {
    StringBuilder result = new StringBuilder(value.length());
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if ((character >= 'a' && character <= 'z')
          || (character >= 'A' && character <= 'Z')
          || (character >= '0' && character <= '9')
          || character == '-'
          || character == '_') {
        result.append(character);
      } else {
        result.append('_');
      }
    }
    return result.toString();
  }
}
