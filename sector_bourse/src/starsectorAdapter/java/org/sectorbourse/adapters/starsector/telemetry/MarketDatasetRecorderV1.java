/*
 * 职责：在开发者模式下把 committed 市场推进转交给 ABI158，由 Rust 生成并落盘市场与公司停产观察数据集。
 * 边界：Java 只解析 common 根、检查 developerMode 与当前 authority/session 身份；不序列化 JSON、
 *       不计算哈希、不写文件，也不保留可写权威。
 * 失败语义：关闭、迟到或普通模式直接跳过；Rust/传输失败只做受控诊断，绝不阻断市场推进。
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
  /** 数据集在 common 下的固定相对根路径。 */
  public static final String ROOT_PATH = "sector_bourse/datasets/market-dataset-v1";

  /** 数据集 schema 标识。 */
  public static final String DATASET_ID = "market-dataset-v1";

  /** 公司停产观察数据集在 common 下的固定相对根路径。 */
  public static final String COMPANY_DISRUPTION_ROOT_PATH =
      "sector_bourse/datasets/company-disruption-observation-v1";

  /** 公司停产观察数据集标识。 */
  public static final String COMPANY_DISRUPTION_DATASET_ID =
      "company-disruption-observation-v1";

  private static final long SCHEMA_VERSION = 1L;
  private static final Logger LOG = Logger.getLogger(MarketDatasetRecorderV1.class);

  /** ABI158 typed 传输端口。 */
  @FunctionalInterface
  interface Transport {
    ResponseEnvelopeV1T invoke(long handleId, SxbOp158RecordMarketDatasetRequestV1T request);
  }

  /** common 根路径来源。 */
  @FunctionalInterface
  interface CommonRootSource {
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
          StarsectorCommonMarketDatasetDirectoryV1::commonRoot,
          new ProductionReporter());

  private final Transport transport;
  private final CommonRootSource commonRootSource;
  private final Reporter reporter;

  MarketDatasetRecorderV1(
      Transport transport, CommonRootSource commonRootSource, Reporter reporter) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.commonRootSource = Objects.requireNonNull(commonRootSource, "commonRootSource");
    this.reporter = Objects.requireNonNull(reporter, "reporter");
  }

  /**
   * 在 Rust committed 市场推进成功后尝试录制一份观察。
   *
   * <p>普通模式、会话关闭或迟到回调在 Java 边界直接跳过；失败只报告诊断，不抛出到市场时钟。
   */
  public static void recordAfterRustMarketAdvance(
      long handleId,
      String generationId,
      long sequence,
      long dayId,
      long tick,
      boolean developerMode,
      boolean sessionOpen,
      boolean authorityCurrent) {
    INSTANCE.record(
        handleId,
        generationId,
        sequence,
        dayId,
        tick,
        developerMode,
        sessionOpen,
        authorityCurrent);
  }

  boolean record(
      long handleId,
      String generationId,
      long sequence,
      long dayId,
      long tick,
      boolean developerMode,
      boolean sessionOpen,
      boolean authorityCurrent) {
    if (!developerMode || !sessionOpen || !authorityCurrent || handleId <= 0L) {
      return false;
    }
    try {
      Optional<String> commonRoot = commonRootSource.resolve();
      if (!commonRoot.isPresent() || commonRoot.get().trim().isEmpty()) {
        throw new IllegalStateException("common dataset root is unavailable");
      }
      SxbOp158RecordMarketDatasetRequestV1T request = new SxbOp158RecordMarketDatasetRequestV1T();
      request.setSchemaVersion(SCHEMA_VERSION);
      request.setCommonRoot(commonRoot.get());
      request.setExpectedGeneration(generationId);
      request.setExpectedSequence(sequence);
      request.setExpectedDayId(dayId);
      request.setExpectedTick(tick);
      request.setDeveloperMode(true);
      ResponseEnvelopeV1T response = transport.invoke(handleId, request);
      LiveRuntimeTypedOperationV1.requireStatus(
          response, LiveStatus.PROJECTED, LiveStatus.REPLAYED);
      SxbOp158RecordMarketDatasetResultV1T result =
          GeneratedLiveOperationBindingsV1.requireResultOp158(response);
      reportDeveloper(
          "outcome="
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
