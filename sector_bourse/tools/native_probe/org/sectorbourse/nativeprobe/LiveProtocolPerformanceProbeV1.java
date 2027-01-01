/*
 * 职责：在真实 JVM + Rust DLL JNI 路径上采集 typed 小帧分配、GC/堆、P50/P95/P99、live handle 生命周期与跨操作连续链证据。
 * 边界：离线 JVM/JNI 探针，不启动游戏、不证明游戏实机帧时或宿主回调时序。
 * 失败语义：握手、typed 响应、失败绑定、回调清理、恢复、关闭或活动 handle 计数异常均以非零退出。
 */
package org.sectorbourse.nativeprobe;

import com.sun.management.ThreadMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveHandleLeaseProbeV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingAuthorityV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.runtime.CashTradingOrderScopeV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbHostRuntimeBootstrapAccountSeedDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapFirstDayObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapImpactPolicyDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapLiquidityPolicyDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapMarketConfigurationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapMarketMetadataDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapParticipantLiquidityObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapParticipantObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapParticipantOpenObservationDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1KindV1;
import sxb.protocol.SxbHostRuntimeBootstrapReservationPolicyDtoV1T;
import sxb.protocol.SxbHostRuntimeBootstrapSideDomainsDtoV1T;
import sxb.protocol.SxbOp007SnapshotRequestV1T;
import sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T;
import sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T;
import sxb.protocol.SxbOp135CalculatePriceChartRequestV1T;
import sxb.protocol.SxbOptionalLongV1T;
import sxb.protocol.SxbPriceChartCalculationsRequestV1KindV1;

/** 真实 JNI typed 协议性能与生命周期离线探针。 */
public final class LiveProtocolPerformanceProbeV1 {
  private static final int SAMPLE_COUNT = 300;
  private static final int LIFECYCLE_CYCLES = 16;

  private LiveProtocolPerformanceProbeV1() {}

  // 本探针由命令行门禁启动，stdout 是结构化证据出口，而不是游戏内调试残留。
  @SuppressWarnings("PMD.SystemPrintln")
  public static void main(String[] arguments) throws Exception {
    if (arguments.length != 1) {
      throw new IllegalArgumentException(
          "usage: LiveProtocolPerformanceProbeV1 <sector_bourse_core.dll>");
    }
    SectorBourseNativeBridge.ProbeResult probe =
        SectorBourseNativeBridge.probe(arguments[0]);
    if (!probe.available()) {
      throw new IllegalStateException("native probe failed: " + probe.diagnosticCode());
    }
    long baselineHandles = SectorBourseNativeBridge.activeLiveHandleCount();
    if (baselineHandles != 0L) {
      throw new IllegalStateException("probe requires zero initial live handles");
    }
    PerformanceEvidence performance = measureStatelessTypedFrames();
    LifecycleEvidence lifecycle = verifyLifecycle();
    if (lifecycle.firstHandleId <= 0L) {
      throw new IllegalStateException("lifecycle probe did not retain its first live handle");
    }
    TypedChainEvidence chain = verifyStatefulTypedChain();
    long finalHandles = SectorBourseNativeBridge.activeLiveHandleCount();
    if (finalHandles != baselineHandles) {
      throw new IllegalStateException(
          "live handle leak: baseline=" + baselineHandles + " final=" + finalHandles);
    }
    System.out.println(
        "BOUNDARY=OFFLINE_JVM_JNI_NOT_GAME_RUNTIME"
            + " abiVersion="
            + probe.abiVersion()
            + " samples="
            + SAMPLE_COUNT
            + " allocatedBytesPerCall="
            + performance.allocatedBytesPerCall
            + " gcCountDelta="
            + performance.gcCountDelta
            + " gcTimeMsDelta="
            + performance.gcTimeMsDelta
            + " heapUsedBytesBefore="
            + performance.heapUsedBefore
            + " heapUsedBytesAfter="
            + performance.heapUsedAfter
            + " heapCommittedBytes="
            + performance.heapCommitted
            + " heapMaxBytes="
            + performance.heapMax
            + " p50Nanos="
            + performance.p50Nanos
            + " p95Nanos="
            + performance.p95Nanos
            + " p99Nanos="
            + performance.p99Nanos
            + " failureBinding=PASS"
            + " callbackCleanup=PASS"
            + " restore=PASS"
            + " close=PASS"
            + " workerLease=PASS"
            + " typedChain=PASS"
            + " typedChainSequence="
            + chain.sequenceAfterDividend
            + " lifecycleCycles="
            + LIFECYCLE_CYCLES
            + " lifecycleHandleId="
            + lifecycle.firstHandleId
            + " activeHandlesBefore="
            + baselineHandles
            + " activeHandlesAfter="
            + finalHandles);
  }

  private static PerformanceEvidence measureStatelessTypedFrames() throws Exception {
    SxbOp135CalculatePriceChartRequestV1T request =
        new SxbOp135CalculatePriceChartRequestV1T();
    request.setTag(SxbPriceChartCalculationsRequestV1KindV1.MovingAverage);
    request.setPeriod(3);
    request.setValues(
        new SxbOptionalLongV1T[] {
          optionalLong(100L), optionalLong(110L), optionalLong(120L), optionalLong(130L)
        });
    for (int index = 0; index < 8; index++) {
      requireCalculated(invokeChart(request));
    }

    System.gc();
    Thread.sleep(80L);
    ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    if (!threads.isThreadAllocatedMemorySupported()) {
      throw new IllegalStateException("JVM thread allocation accounting is unavailable");
    }
    if (!threads.isThreadAllocatedMemoryEnabled()) {
      threads.setThreadAllocatedMemoryEnabled(true);
    }
    long threadId = Thread.currentThread().getId();
    Runtime runtime = Runtime.getRuntime();
    long heapUsedBefore = runtime.totalMemory() - runtime.freeMemory();
    long gcCountBefore = gcCount();
    long gcTimeBefore = gcTimeMs();
    long allocatedBefore = threads.getThreadAllocatedBytes(threadId);
    long[] samples = new long[SAMPLE_COUNT];
    for (int index = 0; index < SAMPLE_COUNT; index++) {
      long start = System.nanoTime();
      requireCalculated(invokeChart(request));
      samples[index] = System.nanoTime() - start;
    }
    long allocatedAfter = threads.getThreadAllocatedBytes(threadId);
    long heapUsedAfter = runtime.totalMemory() - runtime.freeMemory();
    long allocatedDelta = allocatedAfter - allocatedBefore;
    if (allocatedDelta < 0L) {
      throw new IllegalStateException("thread allocation counter regressed");
    }
    Arrays.sort(samples);
    return new PerformanceEvidence(
        allocatedDelta / SAMPLE_COUNT,
        gcCount() - gcCountBefore,
        gcTimeMs() - gcTimeBefore,
        heapUsedBefore,
        heapUsedAfter,
        runtime.totalMemory(),
        runtime.maxMemory(),
        percentile(samples, 0.50d),
        percentile(samples, 0.95d),
        percentile(samples, 0.99d));
  }

  private static ResponseEnvelopeV1T invokeChart(
      SxbOp135CalculatePriceChartRequestV1T request) {
    return LiveRuntimeTypedInvocationV1.invoke(
        LiveOperation.CALCULATE_PRICE_CHART,
        request,
        LiveRuntimeOperationContextV1.Origin.OBSERVER,
        "offline-jni-performance-probe");
  }

  private static void requireCalculated(ResponseEnvelopeV1T response) {
    if (response == null
        || response.getStatus() != LiveStatus.CALCULATED
        || response.getDiagnosticCode() != null
        || response.getOperationContext() == null) {
      throw new IllegalStateException(
          "typed performance response is invalid"
              + (response == null
                  ? " response=null"
                  : " status="
                      + response.getStatus()
                      + " diagnosticCode="
                      + response.getDiagnosticCode()
                      + " diagnostic="
                      + response.getDiagnostic()
                      + " hasContext="
                      + (response.getOperationContext() != null)
                      + " hasObservation="
                      + (response.getObservation() != null)));
    }
  }

  private static LifecycleEvidence verifyLifecycle() {
    long baseline = SectorBourseNativeBridge.activeLiveHandleCount();
    SxbOp114BootstrapHostRuntimeRequestV1T request = bootstrapRequest();
    LiveRuntimeDomainAdapterV1 client =
        LiveRuntimeDomainAdapterV1.bootstrapHostRuntimeClient(request, 0L);
    requireHandleCount(baseline + 1L);
    long handleId = client.handleId();
    String initialStateHash = client.observation().stateHash();

    boolean sequenceRejected = false;
    try {
      client.readRisk("acct-player", "stock-risk-retail-2x-v1", 99L);
    } catch (LiveRuntimeClientException expected) {
      if (!"SXB-LIVE-HANDLE-SEQUENCE".equals(expected.diagnosticCode())) {
        throw new IllegalStateException(
            "sequence rejection was not surfaced from the Rust error contract: "
                + expected.diagnosticCode(),
            expected);
      }
      sequenceRejected = true;
    }
    if (!sequenceRejected || !initialStateHash.equals(client.observation().stateHash())) {
      throw new IllegalStateException("failed sequence binding mutated the live handle");
    }
    requireHandleCount(baseline + 1L);

    AtomicReference<Throwable> foreignThreadFailure = new AtomicReference<Throwable>();
    Thread foreign =
        new Thread(
            () -> {
              try {
                LiveRuntimeTypedInvocationV1.invokeWithHandle(
                    handleId,
                    LiveOperation.SNAPSHOT,
                    new SxbOp007SnapshotRequestV1T(),
                    LiveRuntimeOperationContextV1.Origin.OBSERVER,
                    "offline-jni-foreign-thread");
              } catch (Throwable failure) {
                foreignThreadFailure.set(failure);
              }
            },
            "offline-jni-foreign-thread");
    foreign.start();
    try {
      foreign.join(5_000L);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("foreign-thread probe was interrupted", failure);
    }
    if (foreign.isAlive() || foreignThreadFailure.get() == null) {
      throw new IllegalStateException("foreign-thread handle binding was not rejected");
    }
    requireHandleCount(baseline + 1L);
    try {
      LiveHandleLeaseProbeV1.verify(client);
    } catch (Exception failure) {
      throw new IllegalStateException("native worker lease probe failed", failure);
    }
    requireHandleCount(baseline + 1L);

    LiveRuntimeOperationContextV1 explicitContext =
        LiveRuntimeOperationContextV1.derive(
            LiveRuntimeOperationContextV1.Origin.OBSERVER, "offline-jni-callback");
    try {
      client.withOperationContext(
          explicitContext,
          () -> {
            throw new IllegalStateException("intentional callback failure");
          });
      throw new IllegalStateException("callback failure was not propagated");
    } catch (IllegalStateException expected) {
      if (!"intentional callback failure".equals(expected.getMessage())) {
        throw expected;
      }
    }
    LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exported =
        client.exportCommittedSnapshot();
    if (!initialStateHash.equals(exported.committedStateHash())) {
      throw new IllegalStateException("snapshot export hash drifted after callback failure");
    }
    client.close();
    if (!client.isClosed()) {
      throw new IllegalStateException("live adapter close did not latch");
    }
    requireHandleCount(baseline);

    SxbOp121RestoreCommittedSnapshotRequestV1T restore =
        new SxbOp121RestoreCommittedSnapshotRequestV1T();
    restore.setSnapshotEnvelope(toUnsignedInts(exported.snapshotEnvelope()));
    LiveRuntimeDomainAdapterV1 restored =
        LiveRuntimeDomainAdapterV1.restoreCommittedSnapshot(restore, 0L);
    requireHandleCount(baseline + 1L);
    if (!initialStateHash.equals(restored.observation().stateHash())) {
      throw new IllegalStateException("restored observation state hash mismatch");
    }
    restored.close();
    requireHandleCount(baseline);

    for (int cycle = 0; cycle < LIFECYCLE_CYCLES; cycle++) {
      LiveRuntimeDomainAdapterV1 candidate =
          LiveRuntimeDomainAdapterV1.bootstrapHostRuntimeClient(bootstrapRequest(), 0L);
      requireHandleCount(baseline + 1L);
      candidate.close();
      requireHandleCount(baseline);
      try {
        candidate.exportCommittedSnapshot();
        throw new IllegalStateException("closed adapter still accepts native commands");
      } catch (LiveRuntimeClientException expected) {
        // 关闭后的 owner-thread 访问必须稳定拒绝。
      }
    }
    return new LifecycleEvidence(handleId);
  }

  private static TypedChainEvidence verifyStatefulTypedChain() {
    long baseline = SectorBourseNativeBridge.activeLiveHandleCount();
    LiveRuntimeDomainAdapterV1 client =
        LiveRuntimeDomainAdapterV1.bootstrapHostRuntimeClient(bootstrapRequest(), 0L);
    requireHandleCount(baseline + 1L);
    RustTradingAuthorityV1 authority =
        RustTradingAuthorityV1.fromLiveRuntimeClient(
            client, "acct-player", "stock-risk-retail-2x-v1");
    try {
      if (authority.dividendSnapshot().isPresent()) {
        throw new IllegalStateException("fresh bootstrap unexpectedly contains dividend state");
      }
      long beforeSequence = authority.observation().sequence();
      LiveRuntimeDomainAdapterV1.DividendRuntimeMutationV1 dividend =
          authority.initializeDividendRuntime("runtime-offline-jni-probe-dividend-v1", 1L);
      if (authority.observation().sequence() != beforeSequence + 1L
          || dividend.observation().sequence() != beforeSequence + 1L) {
        throw new IllegalStateException("dividend initialization did not advance one sequence");
      }
      if (authority.hasProductCatalog() || authority.hasProductQuotes()) {
        throw new IllegalStateException("fresh probe unexpectedly contains product state");
      }
      long currentSequence = authority.observation().sequence();
      client.readRisk("acct-player", "stock-risk-retail-2x-v1");
      client.readView("acct-player", "equity:aaa", null);
      client.accountSnapshot("acct-player");
      client.orderSnapshot(
          "acct-player", null, null, CashTradingOrderScopeV1.ALL);
      client.readDividendSnapshot(currentSequence);
      client.readHostRuntimePriceHistory("equity:aaa", 10);
      LiveRuntimeDomainAdapterV1.HostRuntimeSnapshotResultV1 after =
          client.readHostRuntimeSnapshot("acct-player", "stock-risk-retail-2x-v1");
      if (!after.observation().equals(client.observation())
          || after.observation().sequence() != beforeSequence + 1L) {
        throw new IllegalStateException("post-dividend host snapshot observation drifted");
      }
      LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exported =
          client.exportCommittedSnapshot();
      SxbOp121RestoreCommittedSnapshotRequestV1T restore =
          new SxbOp121RestoreCommittedSnapshotRequestV1T();
      restore.setSnapshotEnvelope(toUnsignedInts(exported.snapshotEnvelope()));
      LiveRuntimeDomainAdapterV1 restored =
          LiveRuntimeDomainAdapterV1.restoreCommittedSnapshot(restore, 0L);
      requireHandleCount(baseline + 2L);
      try {
        if (!exported.committedStateHash().equals(restored.observation().stateHash())) {
          throw new IllegalStateException("restored dividend state hash mismatch");
        }
        restored.readHostRuntimeSnapshot("acct-player", "stock-risk-retail-2x-v1");
      } finally {
        restored.close();
        requireHandleCount(baseline + 1L);
      }
      return new TypedChainEvidence(after.observation().sequence());
    } finally {
      authority.close();
      requireHandleCount(baseline);
    }
  }

  private static void requireHandleCount(long expected) {
    long actual = SectorBourseNativeBridge.activeLiveHandleCount();
    if (actual != expected) {
      throw new IllegalStateException(
          "active live handle count mismatch: expected=" + expected + " actual=" + actual);
    }
  }

  private static SxbOp114BootstrapHostRuntimeRequestV1T bootstrapRequest() {
    SxbHostRuntimeBootstrapReservationPolicyDtoV1T reservation =
        new SxbHostRuntimeBootstrapReservationPolicyDtoV1T();
    reservation.setPolicyId("runtime-reservation-v1");
    SxbHostRuntimeBootstrapImpactPolicyDtoV1T impact =
        new SxbHostRuntimeBootstrapImpactPolicyDtoV1T();
    impact.setPressureRetentionPpm(1_000_000L);
    impact.setPressurePerTurnoverBps(20L);
    impact.setPlayerPressureCapBps(100L);
    impact.setRegimePressureTargetBps(0L);
    impact.setMathAlgorithmVersion("market-math-liquidity-v2");
    SxbHostRuntimeBootstrapMarketConfigurationDtoV1T configuration =
        new SxbHostRuntimeBootstrapMarketConfigurationDtoV1T();
    configuration.setMultiInstrumentEnabled(true);
    configuration.setMaximumInstrumentCount(4L);
    configuration.setSynchronizedClockRequired(true);
    configuration.setDynamicInstrumentRegistrationEnabled(false);
    SxbHostRuntimeBootstrapMarketMetadataDtoV1T market =
        new SxbHostRuntimeBootstrapMarketMetadataDtoV1T();
    market.setInstrumentId("equity:aaa");
    market.setInstrumentKind("STOCK");
    market.setCode("AAA");
    market.setLotSizeUnits(1L);
    market.setTickSizeRaw(1L);
    market.setMarginPolicyId("margin-default-v1");
    market.setLiquidityPolicyId("liquidity-default-v1");
    market.setDisplayNameKey("sxb.company.equity.aaa");
    market.setStatus("ACTIVE");
    market.setHasTerminationPolicyId(true);
    market.setTerminationPolicyIdIsNull(true);
    market.setHasFrozenFallbackReferencePriceRaw(true);
    market.setFrozenFallbackReferencePriceRawIsNull(true);
    market.setVolatilityState("NORMAL");
    market.setEventTags(new String[0]);
    market.setInstrumentAvailability("TRADABLE");
    SxbHostRuntimeBootstrapLiquidityPolicyDtoV1T liquidityPolicy =
        new SxbHostRuntimeBootstrapLiquidityPolicyDtoV1T();
    liquidityPolicy.setDailyLiquidityRatePpm(10_000L);
    liquidityPolicy.setTotalSpreadRatePpm(10_000L);
    liquidityPolicy.setMaximumDailyVolumeUnits(1_000_000_000L);
    SxbHostRuntimeBootstrapParticipantOpenObservationDtoV1T open =
        new SxbHostRuntimeBootstrapParticipantOpenObservationDtoV1T();
    open.setInputId("participant-open-probe");
    open.setConfigHash(repeat('c', 64));
    open.setParticipantPolicyVersion(1L);
    open.setInstrumentStateVersion(1L);
    open.setParticipantStateHash(repeat('d', 64));
    open.setHasPreviousDaySummaryHash(true);
    open.setPreviousDaySummaryHashIsNull(true);
    open.setRetailParticipationPpm(250_000L);
    open.setInstitutionParticipationPpm(250_000L);
    open.setFactionParticipationPpm(250_000L);
    open.setDataQuality("VALID");
    SxbHostRuntimeBootstrapParticipantLiquidityObservationDtoV1T liquidity =
        new SxbHostRuntimeBootstrapParticipantLiquidityObservationDtoV1T();
    liquidity.setInputId("participant-liquidity-probe");
    liquidity.setRetailParticipationPpm(250_000L);
    liquidity.setInstitutionParticipationPpm(250_000L);
    liquidity.setFactionParticipationPpm(250_000L);
    SxbHostRuntimeBootstrapParticipantObservationDtoV1T participant =
        new SxbHostRuntimeBootstrapParticipantObservationDtoV1T();
    participant.setPreviousLiquiditySnapshotHash(repeat('0', 64));
    participant.setOpen(open);
    participant.setLiquidity(liquidity);
    SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T lane =
        new SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T();
    lane.setKind(SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1KindV1.Observed);
    lane.setInstrumentId("equity:aaa");
    lane.setExternalReferencePriceRaw(10_000L);
    lane.setSharesOutstandingUnits(1_000_000L);
    lane.setLiquidityPolicy(liquidityPolicy);
    lane.setTickAllocationPolicyVersion(1L);
    lane.setTickShareFactorPpm(1_000_000L);
    lane.setCompanyEvidenceHash(repeat('a', 64));
    lane.setValuationEvidenceHash(repeat('b', 64));
    lane.setParticipant(participant);
    SxbHostRuntimeBootstrapFirstDayObservationDtoV1T firstDay =
        new SxbHostRuntimeBootstrapFirstDayObservationDtoV1T();
    firstDay.setDayId(1L);
    firstDay.setLanes(new SxbHostRuntimeBootstrapRawDayOpenLaneDtoV1T[] {lane});
    SxbHostRuntimeBootstrapAccountSeedDtoV1T account =
        new SxbHostRuntimeBootstrapAccountSeedDtoV1T();
    account.setAccountId("acct-player");
    account.setCashMinorUnits(100_000_000L);
    account.setPositions(new sxb.protocol.SxbHostRuntimeBootstrapPositionSeedDtoV1T[0]);
    SxbOp114BootstrapHostRuntimeRequestV1T request =
        new SxbOp114BootstrapHostRuntimeRequestV1T();
    request.setSchemaVersion(1L);
    request.setRuntimeId("runtime-offline-jni-probe");
    request.setGeneration("0000000001");
    request.setDayId(1L);
    request.setTick(0L);
    request.setTicksPerDay(1L);
    request.setMaxActiveOrders(64L);
    request.setPrimaryInstrumentId("equity:aaa");
    request.setReservationPolicy(reservation);
    request.setImpactPolicy(impact);
    request.setMarketConfiguration(configuration);
    request.setMarkets(new SxbHostRuntimeBootstrapMarketMetadataDtoV1T[] {market});
    request.setFirstDayObservation(firstDay);
    request.setAccounts(new SxbHostRuntimeBootstrapAccountSeedDtoV1T[] {account});
    request.setSideDomains(new SxbHostRuntimeBootstrapSideDomainsDtoV1T());
    return request;
  }

  private static SxbOptionalLongV1T optionalLong(long value) {
    SxbOptionalLongV1T output = new SxbOptionalLongV1T();
    output.setHasValue(true);
    output.setValue(value);
    return output;
  }

  private static int[] toUnsignedInts(byte[] source) {
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
  }

  private static String repeat(char value, int count) {
    char[] output = new char[count];
    Arrays.fill(output, value);
    return new String(output);
  }

  private static long gcCount() {
    long total = 0L;
    for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
      long count = collector.getCollectionCount();
      if (count > 0L) {
        total += count;
      }
    }
    return total;
  }

  private static long gcTimeMs() {
    long total = 0L;
    for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
      long time = collector.getCollectionTime();
      if (time > 0L) {
        total += time;
      }
    }
    return total;
  }

  private static long percentile(long[] sorted, double percentile) {
    int index =
        (int) Math.ceil(percentile * sorted.length) - 1;
    return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
  }

  private static final class PerformanceEvidence {
    final long allocatedBytesPerCall;
    final long gcCountDelta;
    final long gcTimeMsDelta;
    final long heapUsedBefore;
    final long heapUsedAfter;
    final long heapCommitted;
    final long heapMax;
    final long p50Nanos;
    final long p95Nanos;
    final long p99Nanos;

    PerformanceEvidence(
        long allocatedBytesPerCall,
        long gcCountDelta,
        long gcTimeMsDelta,
        long heapUsedBefore,
        long heapUsedAfter,
        long heapCommitted,
        long heapMax,
        long p50Nanos,
        long p95Nanos,
        long p99Nanos) {
      this.allocatedBytesPerCall = allocatedBytesPerCall;
      this.gcCountDelta = gcCountDelta;
      this.gcTimeMsDelta = gcTimeMsDelta;
      this.heapUsedBefore = heapUsedBefore;
      this.heapUsedAfter = heapUsedAfter;
      this.heapCommitted = heapCommitted;
      this.heapMax = heapMax;
      this.p50Nanos = p50Nanos;
      this.p95Nanos = p95Nanos;
      this.p99Nanos = p99Nanos;
    }
  }

  private static final class LifecycleEvidence {
    final long firstHandleId;

    LifecycleEvidence(long firstHandleId) {
      this.firstHandleId = firstHandleId;
    }
  }

  private static final class TypedChainEvidence {
    final long sequenceAfterDividend;

    TypedChainEvidence(long sequenceAfterDividend) {
      this.sequenceAfterDividend = sequenceAfterDividend;
    }
  }
}
