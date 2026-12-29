/*
 * 职责：把 committed 市场推进排入 Rust 内存训练队列，并在游戏保存成功后触发整批落盘。
 * 边界：Java 只解析当前存档的数据集作用域根、检查采集开关与当前 authority/session 身份；不序列化 JSON、
 *       不计算哈希、不写文件，也不保留可写权威。
 * 失败语义：日推进入队无磁盘副作用；关闭、迟到或普通模式直接跳过；保存 flush 或丢弃失败只做
 *           受控诊断，绝不阻断正式存档。
 */
package org.sectorbourse.adapters.starsector.telemetry;

import java.util.Objects;
import java.util.Optional;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp158RecordMarketDatasetRequestV1T;
import sxb.protocol.SxbOp158RecordMarketDatasetResultV1T;

/** 只读市场数据集录制的薄宿主入口。 */
public final class MarketDatasetRecorderV1 {
  /** 市场数据集在存档作用域根下的固定相对路径。 */
  public static final String ROOT_PATH = "market-dataset-v1";

  /** 数据集 schema 标识。 */
  public static final String DATASET_ID = "market-dataset-v1";

  /** 公司停产观察数据集在存档作用域根下的固定相对路径。 */
  public static final String COMPANY_DISRUPTION_ROOT_PATH = "company-disruption-observation-v1";

  /** 公司停产观察数据集标识。 */
  public static final String COMPANY_DISRUPTION_DATASET_ID = "company-disruption-observation-v1";

  /** 只把当前 committed 观察放入 Rust 内存队列，不写磁盘。 */
  public static final String ACTION_ENQUEUE = "ENQUEUE";

  /** 游戏保存成功后将当前会话队列同步写入当前存档的数据集目录。 */
  public static final String ACTION_FLUSH = "FLUSH";

  /** 关闭采集开关或会话清理时丢弃尚未保存的内存观察。 */
  public static final String ACTION_DISCARD = "DISCARD";

  private static final long SCHEMA_VERSION = 1L;
  private static final Logger LOG = Logger.getLogger(MarketDatasetRecorderV1.class);

  /** ABI158 typed 传输端口。 */
  @FunctionalInterface
  interface Transport {
    ResponseEnvelopeV1T invoke(long handleId, SxbOp158RecordMarketDatasetRequestV1T request);
  }

  /** 当前存档的数据集作用域根路径来源；线上字段名 commonRoot 仅为 ABI158 兼容保留。 */
  @FunctionalInterface
  interface DatasetRootSource {
    Optional<String> resolve();
  }

  /** 受控诊断端口，测试可注入而不访问游戏全局。 */
  interface Reporter {
    void developer(String message);

    void warn(String code, Throwable failure);
  }

  private static final MarketDatasetRecorderV1 INSTANCE =
      new MarketDatasetRecorderV1(
          (handleId, request) ->
              LiveRuntimeTypedInvocationV1.invokeWithHandle(
                  handleId,
                  LiveOperation.RECORD_MARKET_DATASET,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "market-dataset:"
                      + request.getExpectedGeneration()
                      + ":"
                      + request.getExpectedDayId()
                      + ":"
                      + request.getExpectedTick()),
          StarsectorSaveMarketDatasetDirectoryV1::datasetScopeRoot,
          new ProductionReporter());

  private final Transport transport;
  private final DatasetRootSource datasetRootSource;
  private final Reporter reporter;

  MarketDatasetRecorderV1(
      Transport transport, DatasetRootSource datasetRootSource, Reporter reporter) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.datasetRootSource = Objects.requireNonNull(datasetRootSource, "datasetRootSource");
    this.reporter = Objects.requireNonNull(reporter, "reporter");
  }

  /**
   * 在 Rust committed 市场推进成功后把观察排入内存队列。
   *
   * <p>此入口不触发文件写入；数据只会在游戏保存成功后的 {@link #flushOnGameSave} 中落盘。
   */
  public static void queueAfterRustMarketAdvance(
      long handleId,
      String generationId,
      long sequence,
      long dayId,
      long tick,
      boolean recordingEnabled,
      boolean sessionOpen,
      boolean authorityCurrent) {
    INSTANCE.invoke(
        handleId,
        generationId,
        sequence,
        dayId,
        tick,
        recordingEnabled,
        sessionOpen,
        authorityCurrent,
        ACTION_ENQUEUE);
  }

  /** 游戏保存成功后同步写出当前会话尚未落盘的全部训练观察。 */
  public static void flushOnGameSave(
      long handleId,
      String generationId,
      long sequence,
      long dayId,
      long tick,
      boolean recordingEnabled,
      boolean sessionOpen,
      boolean authorityCurrent) {
    INSTANCE.invoke(
        handleId,
        generationId,
        sequence,
        dayId,
        tick,
        recordingEnabled,
        sessionOpen,
        authorityCurrent,
        ACTION_FLUSH);
  }

  /** 关闭采集开关时丢弃尚未保存的内存观察，不删除当前存档目录中已经落盘的历史。 */
  public static void discardPendingOnGameSave(
      long handleId,
      String generationId,
      long sequence,
      long dayId,
      long tick,
      boolean recordingEnabled,
      boolean sessionOpen,
      boolean authorityCurrent) {
    INSTANCE.invoke(
        handleId,
        generationId,
        sequence,
        dayId,
        tick,
        recordingEnabled,
        sessionOpen,
        authorityCurrent,
        ACTION_DISCARD);
  }

  boolean invoke(
      long handleId,
      String generationId,
      long sequence,
      long dayId,
      long tick,
      boolean recordingEnabled,
      boolean sessionOpen,
      boolean authorityCurrent,
      String action) {
    boolean requiresRecording = !ACTION_DISCARD.equals(action);
    if ((requiresRecording && !recordingEnabled)
        || !sessionOpen
        || !authorityCurrent
        || handleId <= 0L) {
      return false;
    }
    try {
      String datasetRoot = "";
      if (requiresRecording) {
        Optional<String> resolvedRoot = datasetRootSource.resolve();
        if (!resolvedRoot.isPresent() || resolvedRoot.get().trim().isEmpty()) {
          throw new IllegalStateException("save dataset scope root is unavailable");
        }
        datasetRoot = resolvedRoot.get();
      }
      SxbOp158RecordMarketDatasetRequestV1T request = new SxbOp158RecordMarketDatasetRequestV1T();
      request.setSchemaVersion(SCHEMA_VERSION);
      // ABI158 线上字段保留 commonRoot 名称以兼容既有生成代码，语义已改为当前存档的数据集作用域根。
      request.setCommonRoot(datasetRoot);
      request.setExpectedGeneration(generationId);
      request.setExpectedSequence(sequence);
      request.setExpectedDayId(dayId);
      request.setExpectedTick(tick);
      request.setDeveloperMode(recordingEnabled);
      request.setDatasetAction(action);
      ResponseEnvelopeV1T response = transport.invoke(handleId, request);
      LiveRuntimeTypedOperationV1.requireStatus(
          response, LiveStatus.PROJECTED, LiveStatus.REPLAYED);
      SxbOp158RecordMarketDatasetResultV1T result =
          GeneratedLiveOperationBindingsV1.requireResultOp158(response);
      reportDeveloper(
          "action="
              + action
              + " outcome="
              + Objects.toString(result.getOutcome(), "")
              + " records="
              + result.getRecordCount()
              + " path="
              + Objects.toString(result.getObservationPath(), ""));
      return true;
    } catch (RuntimeException | LinkageError failure) {
      reportWarning("SXB-DATASET-WRITE", failure);
      return false;
    }
  }

  private void reportDeveloper(String message) {
    try {
      reporter.developer(message);
    } catch (RuntimeException | LinkageError ignored) {
      // 诊断不得影响市场推进。
    }
  }

  private void reportWarning(String code, Throwable failure) {
    try {
      reporter.warn(code, failure);
    } catch (RuntimeException | LinkageError ignored) {
      // 诊断不得影响市场推进。
    }
  }

  private static final class ProductionReporter implements Reporter {
    @Override
    public void developer(String message) {
      SectorBourseDiagnosticLog.developer(LOG, "SXB-DEV-DATASET", message);
    }

    @Override
    public void warn(String code, Throwable failure) {
      SectorBourseDiagnosticLog.warn(LOG, code, "market dataset", failure);
    }
  }
}
