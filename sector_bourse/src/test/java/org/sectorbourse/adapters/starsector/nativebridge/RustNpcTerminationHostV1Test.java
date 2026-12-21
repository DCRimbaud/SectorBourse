/*
 * 测试职责：使用包内 fake Transport 和真实规范 wire fixture 验证 NPC 终止宿主适配器的完整命令链与结果映射。
 * 边界：不启动原生库、不访问宿主终止服务或存储，也不运行全量 Gradle 门禁。
 * ABI 形状：回执与状态查询提供 camelCase ledgerTransaction/ledgerTransactions，金额为 minor units、数量为 units。
 * 失败语义：覆盖 APPLIED、REPLAYED、DEFERRED、REJECTED、CONFLICT、RECOVERY_REQUIRED、observation 变化及缺失/畸形响应。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.CompanyLifecycleSnapshotCodec;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.ledger.AccountCode;
import org.sectorbourse.contracts.ledger.LedgerPosting;
import org.sectorbourse.contracts.ledger.LedgerStatus;
import org.sectorbourse.contracts.ledger.LedgerTransaction;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.settlement.CompanyTerminationEventV1;
import org.sectorbourse.contracts.settlement.SettlementCashflowV1;
import org.sectorbourse.contracts.settlement.SettlementHashV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchStatusV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionBatchV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionPlanV1;
import org.sectorbourse.contracts.settlement.TerminationExecutionQueueV1;
import org.sectorbourse.contracts.settlement.TerminationFeePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationKindV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteStatusV1;
import org.sectorbourse.contracts.settlement.TerminationLiquidityQuoteV1;
import org.sectorbourse.contracts.settlement.TerminationPriceReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationPriceRecordV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleStatusV1;
import org.sectorbourse.contracts.settlement.TerminationPriceSampleV1;
import org.sectorbourse.contracts.settlement.TerminationPriceStatusV1;
import org.sectorbourse.contracts.settlement.TerminationQueueStatusV1;
import org.sectorbourse.contracts.settlement.TerminationReferenceBasisV1;
import org.sectorbourse.contracts.settlement.TerminationReferencePricePolicyV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementCommandV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.settlement.TerminationValueKindV1;

/** 验证 Rust NPC 终止宿主的唯一生产提交路径与稳定失败语义。 */
class RustNpcTerminationHostV1Test {
  private static final String ACCOUNT = "acct-termination";
  private static final String KEY = "termination-key-a";
  private static final String GENERATION = "0000000001";
  private static final long DAY = 12L;
  private static final long TICK = 100L;
  private static final long LEDGER_TICK = 200L;
  private static final String MARKET_QUOTE_HASH = repeat('e');
  private static final String EVENTS_HASH = repeat('4');
  private static final String STORE_HASH = repeat('5');
  private static final String COMPANY_DAY_HASH = repeat('6');
  private static final String RUNTIME_HASH = repeat('7');

  @Test
  void appliedReceiptMapsFullArtifactsAndAdvancesOneSequence() {
    TerminationFixture fixture = new TerminationFixture(InstrumentLifecycle.DELIST_PENDING);
    NpcCommandHarness harness = NpcCommandHarness.create(fixture, NpcScenario.APPLIED);

    TerminationSettlementResultV1 applied = harness.execute(fixture.instrumentId, KEY);

    assertEquals(TerminationSettlementStatusV1.APPLIED, applied.status());
    assertTrue(!applied.reasonCode().isPresent());
    assertEquals(fixture.batch.batchId(), applied.batch().get().batchId());
    assertEquals(fixture.cashflow.cashflowId(), applied.cashflow().get().cashflowId());
    assertEquals(fixture.queue.queueId(), applied.queue().get().queueId());
    assertEquals(Quantity.ofUnits(5L), applied.batch().get().batchQuantity());
    assertEquals(Money.ofMinorUnits(500_000L), applied.cashflow().get().netCashflow());
    assertEquals(TerminationQueueStatusV1.SETTLED, applied.queue().get().status());
    assertEquals(1L, harness.sequence());
    assertEquals(repeat('b'), harness.stateHash());
    assertEquals(1, harness.transport.executionCalls);
    Map<String, Object> request = StrictJson.parseObject(harness.transport.lastRequest);
    assertEquals("schemaVersion", request.keySet().iterator().next());
    assertEquals(1L, request.get("schemaVersion"));
    assertEquals(0L, request.get("expectedSequence"));
    assertEquals(ACCOUNT, request.get("accountId"));
    assertEquals(fixture.instrumentId, request.get("instrumentId"));
    assertEquals(KEY, request.get("idempotencyKey"));
    harness.close();
  }

  @Test
  void replayedReceiptMapsStoredArtifactsWithoutAdvancingObservation() {
    TerminationFixture fixture = new TerminationFixture(InstrumentLifecycle.DELIST_PENDING);
    NpcCommandHarness harness = NpcCommandHarness.create(fixture, NpcScenario.REPLAYED);

    TerminationSettlementResultV1 replayed = harness.execute(fixture.instrumentId, KEY);

    assertEquals(TerminationSettlementStatusV1.REPLAYED, replayed.status());
    assertEquals(fixture.batch.batchId(), replayed.batch().get().batchId());
    assertEquals(fixture.cashflow.cashflowId(), replayed.cashflow().get().cashflowId());
    assertEquals(fixture.queue.queueId(), replayed.queue().get().queueId());
    assertEquals(0L, harness.sequence());
    harness.close();
  }

  @Test
  void deferredAndRejectedReceiptsMapReasonCodesWithoutAdvancingObservation() {
    TerminationFixture fixture = new TerminationFixture(InstrumentLifecycle.DELIST_PENDING);
    NpcCommandHarness deferredHarness = NpcCommandHarness.create(fixture, NpcScenario.DEFERRED);
    TerminationSettlementResultV1 deferred = deferredHarness.execute(fixture.instrumentId, KEY);
    assertEquals(TerminationSettlementStatusV1.DEFERRED, deferred.status());
    assertEquals(
        Optional.of(TerminationSettlementReasonCodeV1.NO_LIQUIDITY), deferred.reasonCode());
    assertTrue(!deferred.batch().isPresent());
    assertEquals(0L, deferredHarness.sequence());
    deferredHarness.close();

    NpcCommandHarness rejectedHarness = NpcCommandHarness.create(fixture, NpcScenario.REJECTED);
    TerminationSettlementResultV1 rejected = rejectedHarness.execute(fixture.instrumentId, KEY);
    assertEquals(TerminationSettlementStatusV1.REJECTED, rejected.status());
    assertEquals(
        Optional.of(TerminationSettlementReasonCodeV1.ACTIVE_ORDERS), rejected.reasonCode());
    assertTrue(!rejected.batch().isPresent());
    assertEquals(0L, rejectedHarness.sequence());
    rejectedHarness.close();
  }

  @Test
  void conflictAndRecoveryReceiptsStayNonSuccess() {
    TerminationFixture fixture = new TerminationFixture(InstrumentLifecycle.DELIST_PENDING);
    NpcCommandHarness conflictHarness = NpcCommandHarness.create(fixture, NpcScenario.CONFLICT);
    TerminationSettlementResultV1 conflict = conflictHarness.execute(fixture.instrumentId, KEY);
    assertEquals(TerminationSettlementStatusV1.CONFLICT, conflict.status());
    assertEquals(
        Optional.of(TerminationSettlementReasonCodeV1.IDEMPOTENCY_CONFLICT), conflict.reasonCode());
    conflictHarness.close();

    NpcCommandHarness recoveryHarness =
        NpcCommandHarness.create(fixture, NpcScenario.RECOVERY_REQUIRED);
    TerminationSettlementResultV1 recovery = recoveryHarness.execute(fixture.instrumentId, KEY);
    assertEquals(TerminationSettlementStatusV1.RECOVERY_REQUIRED, recovery.status());
    assertEquals(
        Optional.of(TerminationSettlementReasonCodeV1.RECOVERY_REQUIRED), recovery.reasonCode());
    assertEquals(Optional.of("owner recovery evidence"), recovery.recoveryEvidence());
    recoveryHarness.close();
  }

  @Test
  void malformedReceiptFailsClosedWithoutAdvancingObservation() {
    TerminationFixture fixture = new TerminationFixture(InstrumentLifecycle.DELIST_PENDING);
    NpcCommandHarness malformed = NpcCommandHarness.create(fixture, NpcScenario.MALFORMED);
    assertThrows(RuntimeException.class, () -> malformed.execute(fixture.instrumentId, KEY));
    assertEquals(0L, malformed.sequence());
    malformed.close();
  }

  /** 旧 `ledgerTransactionJson` 字段不能再被 NPC 终止回执接受，失败时 observation 保持不变。 */
  @Test
  void legacyLedgerTransactionJsonReceiptFailsClosedWithoutAdvancingObservation() {
    TerminationFixture fixture = new TerminationFixture(InstrumentLifecycle.DELIST_PENDING);
    NpcCommandHarness legacy = NpcCommandHarness.create(fixture, NpcScenario.LEGACY_LEDGER);
    assertThrows(RuntimeException.class, () -> legacy.execute(fixture.instrumentId, KEY));
    assertEquals(0L, legacy.sequence());
    legacy.close();
  }

  private enum NpcScenario {
    APPLIED,
    REPLAYED,
    DEFERRED,
    REJECTED,
    CONFLICT,
    RECOVERY_REQUIRED,
    MALFORMED,
    LEGACY_LEDGER
  }

  private static final class NpcCommandHarness {
    private final NpcReceiptTransport transport;
    private final Object client;
    private final Method executeMethod;

    private NpcCommandHarness(NpcReceiptTransport transport, Object client, Method executeMethod) {
      this.transport = transport;
      this.client = client;
      this.executeMethod = executeMethod;
    }

    private static NpcCommandHarness create(TerminationFixture fixture, NpcScenario scenario) {
      try {
        URLClassLoader loader = adapterLoader();
        Class<?> clientClass =
            Class.forName(
                "org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1",
                true,
                loader);
        Class<?> transportClass =
            Class.forName(
                "org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1$Transport",
                true,
                loader);
        NpcReceiptTransport transport = new NpcReceiptTransport(fixture, scenario);
        Object proxy = Proxy.newProxyInstance(loader, new Class<?>[] {transportClass}, transport);
        Method initialize =
            clientClass.getDeclaredMethod("initialize", String.class, transportClass);
        initialize.setAccessible(true);
        Object client = invokeUnchecked(initialize, null, "{}", proxy);
        Method execute =
            clientClass.getMethod(
                "executeNpcTermination", String.class, String.class, String.class);
        return new NpcCommandHarness(transport, client, execute);
      } catch (ReflectiveOperationException | IOException failure) {
        throw new IllegalStateException("failed to create ABI123 harness", failure);
      }
    }

    private TerminationSettlementResultV1 execute(String instrumentId, String idempotencyKey) {
      try {
        return (TerminationSettlementResultV1)
            executeMethod.invoke(client, ACCOUNT, instrumentId, idempotencyKey);
      } catch (InvocationTargetException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof RuntimeException) {
          throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
          throw (Error) cause;
        }
        throw new IllegalStateException(cause);
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private long sequence() {
      try {
        Object observation = client.getClass().getMethod("observation").invoke(client);
        return ((Long) observation.getClass().getMethod("sequence").invoke(observation))
            .longValue();
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private String stateHash() {
      try {
        Object observation = client.getClass().getMethod("observation").invoke(client);
        return (String) observation.getClass().getMethod("stateHash").invoke(observation);
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private void close() {
      try {
        client.getClass().getMethod("close").invoke(client);
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private static URLClassLoader adapterLoader() throws IOException {
      Path base = Paths.get("build", "classes", "java");
      if (!Files.isDirectory(base.resolve("starsectorAdapter"))) {
        base = Paths.get("sector_bourse", "build", "classes", "java");
      }
      List<URL> urls = new ArrayList<URL>();
      for (String directory : Arrays.asList("starsectorAdapter", "uiFramework", "lunaApiStub")) {
        Path path = base.resolve(directory);
        if (Files.isDirectory(path)) {
          urls.add(path.toUri().toURL());
        }
      }
      if (urls.isEmpty()) {
        throw new IOException("starsectorAdapter classes are not compiled: " + base);
      }
      return new URLClassLoader(
          urls.toArray(new URL[urls.size()]), RustNpcTerminationHostV1Test.class.getClassLoader());
    }
  }

  private static final class NpcReceiptTransport implements InvocationHandler {
    private final TerminationFixture fixture;
    private final NpcScenario scenario;
    private int executionCalls;
    private String lastRequest;
    private String currentStateHash = repeat('a');
    private long currentSequence;

    private NpcReceiptTransport(TerminationFixture fixture, NpcScenario scenario) {
      this.fixture = fixture;
      this.scenario = scenario;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      switch (method.getName()) {
        case "initialize":
          return envelope("INITIALIZED", 0L, repeat('a'), null);
        case "executeNpcTermination":
          executionCalls++;
          lastRequest = (String) args[1];
          if (scenario == NpcScenario.APPLIED) {
            currentSequence = 1L;
            currentStateHash = repeat('b');
          }
          return envelope(
              envelopeStatus(scenario), currentSequence, currentStateHash, receiptJson());
        case "close":
          return envelope("CLOSED", currentSequence, currentStateHash, null);
        case "toString":
          return "NpcReceiptTransport";
        case "hashCode":
          return Integer.valueOf(System.identityHashCode(proxy));
        case "equals":
          return Boolean.valueOf(proxy == args[0]);
        default:
          throw new UnsupportedOperationException(method.getName());
      }
    }

    private String receiptJson() {
      Map<String, Object> receipt = new LinkedHashMap<String, Object>();
      String status = envelopeStatus(scenario);
      boolean applied =
          scenario == NpcScenario.APPLIED
              || scenario == NpcScenario.REPLAYED
              || scenario == NpcScenario.LEGACY_LEDGER;
      receipt.put("schemaVersion", Long.valueOf(1L));
      receipt.put("status", status);
      receipt.put("reasonCode", failureReason(scenario));
      receipt.put(
          "recoveryEvidence",
          scenario == NpcScenario.RECOVERY_REQUIRED ? "owner recovery evidence" : null);
      receipt.put("accountId", ACCOUNT);
      receipt.put("instrumentId", fixture.instrumentId);
      receipt.put("idempotencyKey", KEY);
      receipt.put("settlementResultJson", settlementResultJson(scenario));
      receipt.put("priceRecordJson", applied ? fixture.priceRecordWire() : null);
      receipt.put("planJson", applied ? fixture.planWire() : null);
      receipt.put("quoteJson", applied ? fixture.quoteJson : null);
      receipt.put("batchJson", applied ? fixture.batchJson : null);
      receipt.put("cashflowJson", applied ? fixture.cashflowJson : null);
      if (scenario == NpcScenario.LEGACY_LEDGER) {
        receipt.put("ledgerTransactionJson", "{}");
      } else {
        receipt.put(
            "ledgerTransaction",
            applied
                ? TerminationFixture.ledgerTransactionWire(fixture.cashflow.ledgerTransaction())
                : null);
      }
      receipt.put("queueJson", applied ? fixture.queueJson : null);
      receipt.put("companySettlement", null);
      receipt.put("terminationEventsStateHash", applied ? EVENTS_HASH : null);
      receipt.put("terminationStoreStateHash", applied ? STORE_HASH : null);
      receipt.put("companyDayStateHash", applied ? COMPANY_DAY_HASH : null);
      if (scenario == NpcScenario.MALFORMED) {
        receipt.remove("planJson");
      }
      return json(receipt);
    }

    private String settlementResultJson(NpcScenario value) {
      if (value == NpcScenario.APPLIED || value == NpcScenario.LEGACY_LEDGER) {
        return fixture.appliedResultJson;
      }
      if (value == NpcScenario.REPLAYED) {
        return fixture.appliedResultJson.replace(
            "\"status\":\"APPLIED\"", "\"status\":\"REPLAYED\"");
      }
      if (value == NpcScenario.MALFORMED) {
        return fixture.appliedResultJson;
      }
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("status", envelopeStatus(value));
      result.put("batch_id", null);
      result.put("cashflow_id", null);
      result.put("queue_id", null);
      result.put("reason_code", failureReason(value));
      result.put(
          "recovery_evidence",
          value == NpcScenario.RECOVERY_REQUIRED ? "owner recovery evidence" : null);
      return json(result);
    }

    private static String envelopeStatus(NpcScenario value) {
      switch (value) {
        case APPLIED:
        case MALFORMED:
        case LEGACY_LEDGER:
          return "APPLIED";
        case REPLAYED:
          return "REPLAYED";
        case DEFERRED:
          return "DEFERRED";
        case REJECTED:
          return "REJECTED";
        case CONFLICT:
          return "CONFLICT";
        case RECOVERY_REQUIRED:
          return "RECOVERY_REQUIRED";
        default:
          throw new IllegalStateException("unknown NPC scenario " + value);
      }
    }

    private static String failureReason(NpcScenario value) {
      switch (value) {
        case DEFERRED:
          return "NO_LIQUIDITY";
        case REJECTED:
          return "ACTIVE_ORDERS";
        case CONFLICT:
          return "IDEMPOTENCY_CONFLICT";
        case RECOVERY_REQUIRED:
          return "RECOVERY_REQUIRED";
        default:
          return null;
      }
    }

    private String envelope(String status, long sequence, String stateHash, String result) {
      String diagnosticCode = "REJECTED".equals(status) ? "\"SXB-LIVE-COMMAND-REJECTED\"" : "null";
      return "{\"status\":\""
          + status
          + "\",\"diagnosticCode\":"
          + diagnosticCode
          + ",\"diagnostic\":null,\"handleId\":1,\"sequence\":"
          + sequence
          + ",\"generation\":\""
          + GENERATION
          + "\",\"dayId\":"
          + DAY
          + ",\"tick\":"
          + TICK
          + ",\"ledgerTick\":"
          + LEDGER_TICK
          + ",\"stateHash\":\""
          + stateHash
          + "\",\"result\":"
          + (result == null ? "null" : result)
          + ",\"snapshotJson\":null}";
    }
  }

  private static Object invokeUnchecked(Method method, Object target, Object... args) {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException failure) {
      Throwable cause = failure.getCause();
      if (cause instanceof RuntimeException) {
        throw (RuntimeException) cause;
      }
      if (cause instanceof Error) {
        throw (Error) cause;
      }
      throw new IllegalStateException(cause);
    } catch (ReflectiveOperationException failure) {
      throw new IllegalStateException(failure);
    }
  }

  private static final class HostHarness {
    private final ScriptedTransport transport;
    private final Object client;
    private final Object host;
    private final Method observationMethod;
    private final Method settleMethod;

    private HostHarness(
        ScriptedTransport transport,
        Object client,
        Object host,
        Class<?> clientClass,
        Class<?> hostClass) {
      this.transport = transport;
      this.client = client;
      this.host = host;
      try {
        this.observationMethod = clientClass.getMethod("observation");
        this.settleMethod = hostClass.getMethod("settle", String.class, String.class);
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private static HostHarness create(TerminationFixture fixture, Scenario scenario) {
      try {
        URLClassLoader loader = adapterLoader();
        Class<?> clientClass =
            Class.forName(
                "org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1",
                true,
                loader);
        Class<?> transportClass =
            Class.forName(
                "org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1$Transport",
                true,
                loader);
        ScriptedTransport script = new ScriptedTransport(fixture, scenario);
        Object proxy = Proxy.newProxyInstance(loader, new Class<?>[] {transportClass}, script);
        Method initialize =
            clientClass.getDeclaredMethod("initialize", String.class, transportClass);
        initialize.setAccessible(true);
        Object client = invokeUnchecked(initialize, null, "{}", proxy);
        Class<?> hostClass =
            Class.forName(
                "org.sectorbourse.adapters.starsector.nativebridge.RustNpcTerminationHostV1",
                true,
                loader);
        Constructor<?> constructor = hostClass.getConstructor(clientClass, String.class);
        Object host = constructor.newInstance(client, ACCOUNT);
        return new HostHarness(script, client, host, clientClass, hostClass);
      } catch (ReflectiveOperationException | IOException failure) {
        throw new IllegalStateException("failed to create isolated host harness", failure);
      }
    }

    private TerminationSettlementResultV1 settle(String instrumentId, String idempotencyKey) {
      try {
        Object value = settleMethod.invoke(host, instrumentId, idempotencyKey);
        return (TerminationSettlementResultV1) value;
      } catch (InvocationTargetException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof RuntimeException) {
          throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
          throw (Error) cause;
        }
        throw new IllegalStateException(cause);
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private long sequence() {
      return ((Long) invokeObservation("sequence")).longValue();
    }

    private String stateHash() {
      return (String) invokeObservation("stateHash");
    }

    private Object invokeObservation(String getter) {
      try {
        Object observation = observationMethod.invoke(client);
        return observation.getClass().getMethod(getter).invoke(observation);
      } catch (InvocationTargetException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof RuntimeException) {
          throw (RuntimeException) cause;
        }
        throw new IllegalStateException(cause);
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private static URLClassLoader adapterLoader() throws IOException {
      Path base = Paths.get("build", "classes", "java");
      if (!Files.isDirectory(base.resolve("starsectorAdapter"))) {
        base = Paths.get("sector_bourse", "build", "classes", "java");
      }
      List<URL> urls = new ArrayList<URL>();
      for (String directory : Arrays.asList("starsectorAdapter", "uiFramework", "lunaApiStub")) {
        Path path = base.resolve(directory);
        if (Files.isDirectory(path)) {
          urls.add(path.toUri().toURL());
        }
      }
      if (urls.isEmpty()) {
        throw new IOException("starsectorAdapter classes are not compiled: " + base);
      }
      return new URLClassLoader(
          urls.toArray(new URL[urls.size()]), RustNpcTerminationHostV1Test.class.getClassLoader());
    }

    private static Object invokeUnchecked(Method method, Object target, Object... args) {
      try {
        return method.invoke(target, args);
      } catch (InvocationTargetException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof RuntimeException) {
          throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
          throw (Error) cause;
        }
        throw new IllegalStateException(cause);
      } catch (ReflectiveOperationException failure) {
        throw new IllegalStateException(failure);
      }
    }
  }

  private enum Scenario {
    NORMAL,
    PRICE_DEFERRED,
    SETTLE_DEFERRED,
    SETTLE_REJECTED,
    CONFLICT,
    RECOVERY,
    STALE,
    MISSING_COMMITTED_PLAN,
    MALFORMED_COMMAND
  }

  private static final class ScriptedTransport implements InvocationHandler {
    private final TerminationFixture fixture;
    private final Scenario scenario;
    private final List<String> terminationActions = new ArrayList<String>();
    private final List<String> terminationRequests = new ArrayList<String>();
    private final Map<String, List<String>> requestsByAction =
        new LinkedHashMap<String, List<String>>();
    private long sequence;
    private String stateHash = stateHash(0L);
    private boolean committed;
    private boolean eventCommitted;
    private boolean deferredPriceCommitted;
    private int settleAppliedCalls;
    private int settleReplayedCalls;

    private ScriptedTransport(TerminationFixture fixture, Scenario scenario) {
      this.fixture = fixture;
      this.scenario = scenario;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      switch (method.getName()) {
        case "initialize":
          return initialize((String) args[0]);
        case "readCommittedHostView":
          return readCommittedHostView();
        case "readOfficialCloseHistory":
          return readOfficialCloseHistory();
        case "terminationCommand":
          return terminationCommand((String) args[1]);
        case "readTerminationState":
          return readTerminationState((String) args[1]);
        case "toString":
          return "ScriptedTerminationTransport";
        case "hashCode":
          return Integer.valueOf(System.identityHashCode(this));
        case "equals":
          return Boolean.valueOf(proxy == args[0]);
        default:
          throw new UnsupportedOperationException(method.getName());
      }
    }

    private String initialize(String requestJson) {
      return envelope("INITIALIZED", 0L, stateHash, null, null);
    }

    private String readCommittedHostView() {
      return envelope("COMMITTED_HOST_VIEW", sequence, stateHash, hostViewJson(), null);
    }

    private String readOfficialCloseHistory() {
      return envelope(
          "OFFICIAL_CLOSE_HISTORY", sequence, stateHash, officialCloseHistoryJson(), null);
    }

    private String terminationCommand(String requestJson) {
      Map<String, Object> request = StrictJson.parseObject(requestJson);
      String action = (String) request.get("action");
      terminationActions.add(action);
      terminationRequests.add(requestJson);
      List<String> actionRequests = requestsByAction.get(action);
      if (actionRequests == null) {
        actionRequests = new ArrayList<String>();
        requestsByAction.put(action, actionRequests);
      }
      actionRequests.add(requestJson);
      if (scenario == Scenario.MALFORMED_COMMAND) {
        return "{";
      }
      if (scenario == Scenario.CONFLICT) {
        return errorEnvelope(
            "SXB-LIVE-REPLAY-CONFLICT",
            "ERROR",
            "RECOVERABLE",
            true,
            "sxb.error.ui.stale_snapshot",
            "STALE_VERSION");
      }
      if (scenario == Scenario.RECOVERY) {
        return errorEnvelope(
            "SXB-LIVE-RECOVERY-REQUIRED",
            "CRITICAL",
            "RECOVERY_REQUIRED",
            false,
            "sxb.error.ui.recovery_required",
            null);
      }
      if (scenario == Scenario.STALE) {
        return envelope("APPLIED", sequence, stateHash, recordEventResultJson("CREATED"), null);
      }
      long expectedSequence = ((Long) request.get("expectedSequence")).longValue();
      if (expectedSequence != sequence) {
        throw new IllegalStateException(
            "request sequence " + expectedSequence + " differs from " + sequence);
      }
      switch (action) {
        case "RECORD_EVENT":
          if (eventCommitted) {
            return envelope(
                "REPLAYED", sequence, stateHash, recordEventResultJson("EXISTING"), null);
          }
          eventCommitted = true;
          return applied(recordEventResultJson("CREATED"));
        case "EVALUATE_PRICE":
          if (scenario == Scenario.PRICE_DEFERRED) {
            if (deferredPriceCommitted) {
              return envelope(
                  "REPLAYED",
                  sequence,
                  stateHash,
                  evaluatePriceResultJson(
                      "EXISTING", "null", fixture.deferredRecordWire(), "DEFERRED"),
                  null);
            }
            deferredPriceCommitted = true;
            return envelope(
                "APPLIED",
                advance(),
                stateHash,
                evaluatePriceResultJson(
                    "DEFERRED",
                    "\"SAMPLE_INSUFFICIENT\"",
                    fixture.deferredRecordWire(),
                    "DEFERRED"),
                null);
          }
          return applied(
              evaluatePriceResultJson("CREATED", "null", fixture.priceRecordWire(), "CERTIFIED"));
        case "ISSUE_PLAN":
          return applied(issuePlanResultJson());
        case "REGISTER_QUOTE":
          String quoteJson = (String) request.get("quoteJson");
          if (!fixture.quoteJson.equals(quoteJson)) {
            throw new IllegalStateException("adapter quote JSON differs from fixture");
          }
          return applied(registerQuoteResultJson(quoteJson));
        case "SETTLE":
          String commandJson = (String) request.get("commandJson");
          if (!fixture.commandJson.equals(commandJson)) {
            throw new IllegalStateException("adapter command JSON differs from fixture");
          }
          if (scenario == Scenario.SETTLE_DEFERRED) {
            return envelope(
                "DEFERRED",
                sequence,
                stateHash,
                settleResultJson("DEFERRED", "NO_LIQUIDITY", false, false),
                null);
          }
          if (scenario == Scenario.SETTLE_REJECTED) {
            return envelope(
                "REJECTED",
                sequence,
                stateHash,
                settleResultJson("REJECTED", "ACTIVE_ORDERS", false, false),
                "SXB-LIVE-COMMAND-REJECTED");
          }
          if (committed) {
            settleReplayedCalls++;
            return envelope(
                "REPLAYED",
                sequence,
                stateHash,
                settleResultJson("REPLAYED", null, true, false),
                null);
          }
          committed = true;
          settleAppliedCalls++;
          return envelope(
              "APPLIED", advance(), stateHash, settleResultJson("APPLIED", null, true, true), null);
        default:
          throw new IllegalArgumentException("unsupported action " + action);
      }
    }

    private String readTerminationState(String requestJson) {
      Map<String, Object> request = StrictJson.parseObject(requestJson);
      String settlementKey = (String) request.get("settlementIdempotencyKey");
      boolean found = committed && KEY.equals(settlementKey);
      boolean includePrice = request.containsKey("priceRecordId");
      boolean includePlan = request.containsKey("planId");
      boolean includeQuote = request.containsKey("quoteId");
      Map<String, Object> query = new LinkedHashMap<String, Object>();
      if (includePrice) {
        query.put("priceRecordJson", fixture.priceRecordWire());
      }
      if (includePlan) {
        query.put(
            "planJson", scenario == Scenario.MISSING_COMMITTED_PLAN ? null : fixture.planWire());
      }
      if (includeQuote) {
        query.put("quoteJson", fixture.quoteJson);
      }
      if (settlementKey != null) {
        Map<String, Object> settlement = new LinkedHashMap<String, Object>();
        settlement.put("found", Boolean.valueOf(found));
        settlement.put("commandJson", found ? fixture.commandJson : null);
        settlement.put("resultJson", found ? fixture.appliedResultJson : null);
        query.put("settlement", settlement);
      }
      if (found || includePlan) {
        query.put(
            "queueJson",
            found ? Collections.singletonList(fixture.queueJson) : Collections.emptyList());
        query.put(
            "batchJson",
            found ? Collections.singletonList(fixture.batchJson) : Collections.emptyList());
        query.put(
            "cashflowJson",
            found ? Collections.singletonList(fixture.cashflowJson) : Collections.emptyList());
        query.put(
            "ledgerTransactions",
            found
                ? Collections.singletonList(
                    TerminationFixture.ledgerTransactionWire(fixture.cashflow.ledgerTransaction()))
                : Collections.emptyList());
      }
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("schemaVersion", Long.valueOf(1L));
      result.put(
          "terminationEvents",
          domainView(found ? "AVAILABLE" : "EMPTY", found ? EVENTS_HASH : null, found ? 1L : 0L));
      result.put("terminationStore", storeView(found));
      result.put("companyDayStateHash", found ? COMPANY_DAY_HASH : null);
      result.put("query", query);
      return envelope("TERMINATION_STATE", sequence, stateHash, json(result), null);
    }

    private long advance() {
      sequence++;
      stateHash = stateHash(sequence);
      return sequence;
    }

    private String applied(String resultJson) {
      return envelope("APPLIED", advance(), stateHash, resultJson, null);
    }

    private String recordEventResultJson(String outcome) {
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("action", "RECORD_EVENT");
      result.put("outcome", outcome);
      result.put("event", StrictJson.parseObject(fixture.eventWire()));
      result.put("terminationEventsStateHash", EVENTS_HASH);
      result.put("terminationStoreStateHash", STORE_HASH);
      return json(result);
    }

    private String evaluatePriceResultJson(
        String outcome, String reasonJson, String recordJson, String recordStatus) {
      Map<String, Object> record = StrictJson.parseObject(recordJson);
      boolean rejected = "REJECTED".equals(outcome);
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("action", "EVALUATE_PRICE");
      result.put("outcome", outcome);
      result.put(
          "reasonCode", rejected || "DEFERRED".equals(outcome) ? "SAMPLE_INSUFFICIENT" : null);
      result.put("recordId", rejected ? null : record.get("record_id"));
      result.put("recordHash", rejected ? null : record.get("record_hash"));
      result.put("recordVersion", rejected ? null : record.get("record_version"));
      result.put("recordStatus", rejected ? null : recordStatus);
      result.put("exactCandidateKey", rejected ? null : "candidate");
      result.put("priceRecordJson", rejected ? null : recordJson);
      result.put("terminationStoreStateHash", STORE_HASH);
      return json(result);
    }

    private String issuePlanResultJson() {
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("action", "ISSUE_PLAN");
      result.put("outcome", "CREATED");
      result.put("planId", fixture.plan.planId());
      result.put("planHash", fixture.plan.planHash());
      result.put("planJson", fixture.planWire());
      result.put("priceRecordJson", fixture.priceRecordWire());
      result.put("terminationStoreStateHash", STORE_HASH);
      return json(result);
    }

    private String registerQuoteResultJson(String quoteJson) {
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("action", "REGISTER_QUOTE");
      result.put("outcome", "CREATED");
      result.put("quoteId", fixture.quote.quoteId());
      result.put("quoteHash", fixture.quote.quoteHash());
      result.put("planId", fixture.plan.planId());
      result.put("quoteJson", quoteJson);
      result.put("terminationStoreStateHash", STORE_HASH);
      return json(result);
    }

    private String settleResultJson(
        String status, String failureReason, boolean successPayload, boolean companySettlement) {
      String innerStatus = "REPLAYED".equals(status) ? "REPLAYED" : status;
      String resultJson =
          "{\"status\":\""
              + innerStatus
              + "\",\"batch_id\":"
              + (successPayload ? "\"" + fixture.batch.batchId() + "\"" : "null")
              + ",\"cashflow_id\":"
              + (successPayload ? "\"" + fixture.cashflow.cashflowId() + "\"" : "null")
              + ",\"queue_id\":"
              + (successPayload ? "\"" + fixture.queue.queueId() + "\"" : "null")
              + ",\"reason_code\":"
              + (failureReason == null ? "null" : "\"" + failureReason + "\"")
              + ",\"recovery_evidence\":null}";
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("action", "SETTLE");
      result.put("status", innerStatus);
      result.put("reasonCode", failureReason);
      result.put("recoveryEvidence", null);
      result.put("commandIdempotencyKey", KEY);
      result.put("settlementCommandJson", fixture.commandJson);
      result.put("settlementResultJson", resultJson);
      result.put("batchId", successPayload ? fixture.batch.batchId() : null);
      result.put("cashflowId", successPayload ? fixture.cashflow.cashflowId() : null);
      result.put("queueId", successPayload ? fixture.queue.queueId() : null);
      result.put(
          "ledgerTransactionId", successPayload ? fixture.cashflow.ledgerTransactionId() : null);
      result.put(
          "ledgerTransaction",
          successPayload
              ? TerminationFixture.ledgerTransactionWire(fixture.cashflow.ledgerTransaction())
              : null);
      result.put("batchJson", successPayload ? fixture.batchJson : null);
      result.put("cashflowJson", successPayload ? fixture.cashflowJson : null);
      result.put("queueJson", successPayload ? fixture.queueJson : null);
      if (successPayload && companySettlement) {
        Map<String, Object> company = new LinkedHashMap<String, Object>();
        company.put("companyId", fixture.companyId);
        company.put("expectedCompanyStateHash", fixture.companyState.stateHash());
        company.put("cashflowId", fixture.cashflow.cashflowId());
        company.put("cashflowPayloadHash", fixture.cashflow.cashflowPayloadHash());
        company.put("settlementGameDay", Long.valueOf(DAY));
        result.put("companySettlement", company);
      } else {
        result.put("companySettlement", null);
      }
      result.put("companyDayStateHash", successPayload ? COMPANY_DAY_HASH : null);
      result.put("terminationStoreStateHash", STORE_HASH);
      return json(result);
    }

    private String hostViewJson() {
      Map<String, Object> observation = new LinkedHashMap<String, Object>();
      observation.put("sequence", Long.valueOf(sequence));
      observation.put("generation", GENERATION);
      observation.put("dayId", Long.valueOf(DAY));
      observation.put("tick", Long.valueOf(TICK));
      observation.put("ledgerTick", Long.valueOf(LEDGER_TICK));
      observation.put("stateHash", stateHash);
      observation.put("runtimeStateHash", RUNTIME_HASH);

      Map<String, Object> quote = StrictJson.parseObject(marketQuoteJson());
      Map<String, Object> market = new LinkedHashMap<String, Object>();
      market.put("primaryInstrumentId", fixture.instrumentId);
      market.put("dayId", Long.valueOf(DAY));
      market.put("tick", Long.valueOf(TICK));
      market.put("ledgerTick", Long.valueOf(LEDGER_TICK));
      market.put("quotes", Collections.singletonList(quote));
      market.put("tickConsumed", Collections.singletonMap(fixture.instrumentId, Long.valueOf(0L)));
      market.put("dayConsumed", Collections.singletonMap(fixture.instrumentId, Long.valueOf(0L)));

      Map<String, Object> account = StrictJson.parseObject(accountJson());
      Map<String, Object> orders = new LinkedHashMap<String, Object>();
      orders.put("accountId", ACCOUNT);
      orders.put("instrumentId", null);
      orders.put("orderId", null);
      orders.put("scope", "ALL");
      orders.put("orders", Collections.emptyList());
      Map<String, Object> risk = new LinkedHashMap<String, Object>();
      risk.put("available", Boolean.FALSE);
      risk.put("view", StrictJson.parseObject(riskUnavailableJson()));
      Map<String, Object> sides = StrictJson.parseObject(sideDomainsJson());
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("schemaVersion", Long.valueOf(1L));
      result.put("observation", observation);
      result.put("market", market);
      result.put("account", account);
      result.put("orders", orders);
      result.put("risk", risk);
      result.put("sideDomains", sides);
      return json(result);
    }

    private String marketQuoteJson() {
      Map<String, Object> quote = new LinkedHashMap<String, Object>();
      quote.put("schemaVersion", Long.valueOf(1L));
      quote.put("canonicalEncodingVersion", Long.valueOf(1L));
      quote.put("instrumentId", fixture.instrumentId);
      quote.put("tick", Long.valueOf(TICK));
      quote.put("dayId", Long.valueOf(DAY));
      quote.put("generationId", GENERATION);
      quote.put("cleanMarkRaw", Long.valueOf(100_000L));
      quote.put("bidRaw", Long.valueOf(99_000L));
      quote.put("askRaw", Long.valueOf(101_000L));
      quote.put("spreadBps", Long.valueOf(10_000L));
      quote.put("effectiveSpreadBps", Long.valueOf(10_000L));
      quote.put("lotSizeUnits", Long.valueOf(1L));
      quote.put("baseVolumeAtOpenUnits", Long.valueOf(1_000L));
      quote.put("tickBudgetUnits", Long.valueOf(100L));
      quote.put("dailyPlayerBudgetUnits", Long.valueOf(100L));
      quote.put("dailyPlayerConsumedUnits", Long.valueOf(0L));
      quote.put("permanentImpact", Long.valueOf(0L));
      quote.put("temporaryImpactCapBps", Long.valueOf(10_000L));
      quote.put("permanentImpactCapBps", Long.valueOf(10_000L));
      quote.put("inventoryPressureBps", Long.valueOf(0L));
      quote.put("inventoryPressureCapBps", Long.valueOf(10_000L));
      quote.put("impactStateVersion", Long.valueOf(1L));
      quote.put("impactStateHash", RUNTIME_HASH);
      quote.put("liquidityPolicyVersion", Long.valueOf(1L));
      quote.put("liquidityPolicyHash", RUNTIME_HASH);
      quote.put("marketBaseSnapshotHash", RUNTIME_HASH);
      quote.put("participantOpenInputId", "open-input");
      quote.put("participantOpenInputHash", RUNTIME_HASH);
      quote.put("participantLiquidityInputId", "liquidity-input");
      quote.put("participantLiquidityInputHash", RUNTIME_HASH);
      quote.put("stateVersion", Long.valueOf(1L));
      quote.put("snapshotHash", MARKET_QUOTE_HASH);
      return json(quote);
    }

    private String accountJson() {
      Map<String, Object> cash = new LinkedHashMap<String, Object>();
      cash.put("freeMinorUnits", Long.valueOf(1_000_000L));
      cash.put("reservedOrderMinorUnits", Long.valueOf(0L));
      cash.put("restrictedShortMinorUnits", Long.valueOf(0L));
      cash.put("settlementHoldbackMinorUnits", Long.valueOf(0L));
      cash.put("payableReserveMinorUnits", Long.valueOf(0L));
      cash.put("totalMinorUnits", Long.valueOf(1_000_000L));
      cash.put("ledgerVersion", Long.valueOf(1L));
      cash.put("ledgerHash", RUNTIME_HASH);
      Map<String, Object> account = new LinkedHashMap<String, Object>();
      account.put("accountId", ACCOUNT);
      account.put("cash", cash);
      account.put("positions", Collections.emptyList());
      account.put("openReservations", Collections.emptyList());
      account.put("recentFills", Collections.emptyList());
      account.put("recentLedgerEvents", Collections.emptyList());
      Map<String, Object> realized = new LinkedHashMap<String, Object>();
      realized.put("available", Boolean.FALSE);
      realized.put("valueMinorUnits", null);
      realized.put("source", "TEST");
      realized.put("unavailableReason", "UNAVAILABLE");
      account.put("realizedPnl", realized);
      Map<String, Object> unrealized = new LinkedHashMap<String, Object>();
      unrealized.put("positions", Collections.emptyList());
      unrealized.put("totalUnrealizedPnlMinorUnits", null);
      unrealized.put("totalCostBasisMinorUnits", null);
      unrealized.put("direction", "UNAVAILABLE");
      unrealized.put("complete", Boolean.FALSE);
      unrealized.put("returnPercentText", "-");
      account.put("unrealizedPnlSummary", unrealized);
      account.put("lifecycleTerminalStatuses", Collections.emptyList());
      Map<String, Object> evidence = new LinkedHashMap<String, Object>();
      evidence.put("source", "COMMITTED_LIVE_RUNTIME_STATE_HASH");
      evidence.put("snapshotStateHash", stateHash);
      account.put("evidence", evidence);
      return json(account);
    }

    private static String riskUnavailableJson() {
      return "{\"evaluationStatus\":\"UNAVAILABLE\",\"riskStatus\":null,"
          + "\"reasonCode\":\"MISSING_MARK\",\"riskPolicyId\":\"stock-risk-retail-2x-v1\","
          + "\"riskPolicyHash\":\""
          + RUNTIME_HASH
          + "\",\"snapshot\":null,\"riskAccountProjection\":{\"riskPositionOrder\":[],"
          + "\"borrow\":{\"pools\":[],\"contracts\":[],\"recalledContractCount\":0,"
          + "\"buyInRequiredContractCount\":0,\"borrowDataUnavailable\":false},"
          + "\"activeRiskOrderCount\":0},\"circuitBreakers\":[]}";
    }

    private String sideDomainsJson() {
      String unbound =
          "{\"status\":\"UNBOUND\",\"stateHash\":null,\"snapshotJson\":null,"
              + "\"itemCount\":null,\"reasonCode\":\"OPTIONAL_SIDE_DOMAIN_NOT_BOUND\"}";
      Map<String, Object> sides = new LinkedHashMap<String, Object>();
      sides.put("productCatalog", StrictJson.parseObject(unbound));
      sides.put("productQuotes", StrictJson.parseObject(unbound));
      sides.put("fundRuntime", StrictJson.parseObject(unbound));
      sides.put("dividendRuntime", StrictJson.parseObject(unbound));
      sides.put("campaignStartConfiguration", StrictJson.parseObject(unbound));
      sides.put(
          "companyLifecycle",
          boundDomain(fixture.companySnapshotJson, fixture.snapshot.stateHash(), 1L));
      sides.put("companyDay", boundDomain("{}", COMPANY_DAY_HASH, 1L));
      sides.put("industryDisruption", boundDomain("{}", RUNTIME_HASH, 0L));
      sides.put("terminationEvents", StrictJson.parseObject(unbound));
      sides.put("terminationStore", StrictJson.parseObject(unbound));
      return json(sides);
    }

    private static Map<String, Object> boundDomain(String snapshotJson, String hash, long count) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("status", "AVAILABLE");
      value.put("stateHash", hash);
      value.put("snapshotJson", snapshotJson);
      value.put("itemCount", Long.valueOf(count));
      value.put("reasonCode", null);
      return value;
    }

    private String officialCloseHistoryJson() {
      List<Map<String, Object>> snapshots = new ArrayList<Map<String, Object>>();
      for (long day = 3L; day <= 12L; day++) {
        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("snapshotId", "close-" + day);
        snapshot.put("gameDay", Long.valueOf(day));
        snapshot.put("officialCloseRaw", Long.valueOf(100_000L));
        snapshot.put("rawObservationCount", Long.valueOf(1L));
        snapshot.put("eligibleObservationCount", Long.valueOf(1L));
        snapshot.put("capturedTick", Long.valueOf(0L));
        snapshot.put("sourceStateVersion", Long.valueOf(day));
        snapshot.put("sourceHash", shaHex(day));
        snapshots.add(snapshot);
      }
      Map<String, Object> result = new LinkedHashMap<String, Object>();
      result.put("policyId", "sxb-official-close-tick-median-v1");
      result.put("policyVersion", Long.valueOf(1L));
      result.put("instrumentId", fixture.instrumentId);
      result.put("throughGameDay", Long.valueOf(DAY));
      result.put("targetWindowDays", Long.valueOf(10L));
      result.put("availability", "CERTIFIED_SAMPLES");
      result.put("availableCount", Long.valueOf(10L));
      result.put("snapshots", snapshots);
      return json(result);
    }

    private String envelope(
        String status,
        long sequenceValue,
        String stateHashValue,
        String resultJson,
        String diagnosticCode) {
      Map<String, Object> envelope = new LinkedHashMap<String, Object>();
      envelope.put("status", status);
      envelope.put("diagnosticCode", diagnosticCode);
      envelope.put("diagnostic", null);
      envelope.put("handleId", Long.valueOf(41L));
      envelope.put("sequence", Long.valueOf(sequenceValue));
      envelope.put("generation", GENERATION);
      envelope.put("dayId", Long.valueOf(DAY));
      envelope.put("tick", Long.valueOf(TICK));
      envelope.put("ledgerTick", Long.valueOf(LEDGER_TICK));
      envelope.put("stateHash", stateHashValue);
      envelope.put("result", resultJson == null ? null : StrictJson.parseObject(resultJson));
      envelope.put("snapshotJson", null);
      return json(envelope);
    }

    private String errorEnvelope(
        String code,
        String severity,
        String recoverability,
        boolean retryable,
        String playerMessageKey,
        String domainReasonCode) {
      Map<String, Object> envelope = new LinkedHashMap<String, Object>();
      envelope.put("status", "ERROR");
      envelope.put("diagnosticCode", code);
      envelope.put("diagnostic", "scripted failure");
      envelope.put("handleId", Long.valueOf(41L));
      envelope.put("sequence", Long.valueOf(sequence));
      envelope.put("generation", GENERATION);
      envelope.put("dayId", Long.valueOf(DAY));
      envelope.put("tick", Long.valueOf(TICK));
      envelope.put("ledgerTick", Long.valueOf(LEDGER_TICK));
      envelope.put("stateHash", stateHash);
      envelope.put("result", null);
      envelope.put("snapshotJson", null);
      envelope.put("severity", severity);
      envelope.put("recoverability", recoverability);
      envelope.put("retryable", Boolean.valueOf(retryable));
      envelope.put("playerMessageKey", playerMessageKey);
      envelope.put("operationId", "sxb-op-test");
      envelope.put("domainReasonCode", domainReasonCode);
      return json(envelope);
    }

    private static Map<String, Object> domainView(String status, String hash, long count) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("status", status);
      value.put("stateHash", hash);
      value.put("count", Long.valueOf(count));
      value.put("snapshotJson", null);
      return value;
    }

    private static Map<String, Object> storeView(boolean found) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("status", found ? "AVAILABLE" : "EMPTY");
      value.put("stateHash", found ? STORE_HASH : null);
      Map<String, Object> counts = new LinkedHashMap<String, Object>();
      long count = found ? 1L : 0L;
      counts.put("priceRecords", Long.valueOf(count));
      counts.put("plans", Long.valueOf(count));
      counts.put("settlementEntries", Long.valueOf(count));
      counts.put("queues", Long.valueOf(count));
      counts.put("batches", Long.valueOf(count));
      counts.put("cashflows", Long.valueOf(count));
      counts.put("quotes", Long.valueOf(count));
      value.put("counts", counts);
      value.put("snapshotJson", null);
      value.put("ledgerTransactions", null);
      return value;
    }

    private int actionCount(String action) {
      List<String> values = requestsByAction.get(action);
      return values == null ? 0 : values.size();
    }

    private Map<String, Object> requestFor(String action) {
      return StrictJson.parseObject(terminationRequest(action, 0));
    }

    private Map<String, Object> requestFor(String action, int index) {
      return StrictJson.parseObject(terminationRequest(action, index));
    }

    private String terminationRequest(String action, int index) {
      return requestsByAction.get(action).get(index);
    }
  }

  private static final class TerminationFixture {
    private final CompanyLifecycleStateV1 companyState;
    private final CompanyLifecycleSnapshotV1 snapshot;
    private final String companySnapshotJson;
    private final String companyId;
    private final String instrumentId;
    private final CompanyTerminationEventV1 event;
    private final TerminationFeePolicyV1 feePolicy;
    private final TerminationReferencePricePolicyV1 pricePolicy;
    private final TerminationPriceRecordV1 record;
    private final TerminationExecutionPlanV1 plan;
    private final TerminationLiquidityQuoteV1 quote;
    private final TerminationSettlementCommandV1 command;
    private final TerminationExecutionBatchV1 batch;
    private final SettlementCashflowV1 cashflow;
    private final TerminationExecutionQueueV1 queue;
    private final String marketEvidenceHash;
    private final String quoteJson;
    private final String commandJson;
    private final String appliedResultJson;
    private final String batchJson;
    private final String cashflowJson;
    private final String queueJson;

    private TerminationFixture(InstrumentLifecycle lifecycle) {
      companyState = companyState(lifecycle);
      snapshot =
          new CompanyLifecycleSnapshotV1(
              Collections.singletonList(companyState),
              Collections.emptyList(),
              Collections.emptyList(),
              1L);
      companySnapshotJson = CompanyLifecycleSnapshotCodec.encode(snapshot);
      companyId = companyState.identity().companyId();
      instrumentId = EquityInstrumentIdentityV1.forCompany(companyState.identity());
      feePolicy =
          new TerminationFeePolicyV1(
              "sxb-termination-fee-v1",
              1,
              RatePpm.ofUnitInterval(0L),
              Money.zero(),
              RateBps.ofMinorUnits(0L));
      pricePolicy =
          TerminationReferencePricePolicyV1.stockDefaultV1(
              "sxb-stock-termination-v1", 1, Price.ofRaw(1L));
      String eventKey = KEY + "-event-" + DAY + "-" + LEDGER_TICK;
      String eventId =
          SettlementHashV1.derivedId(
              "npc-termination-event", eventKey + "|" + companyId + "|" + instrumentId);
      event = terminationEvent(eventId, eventKey, companyState.stateHash());
      record = certifiedRecord(event, pricePolicy, feePolicy);
      String budgetHash = SettlementHashV1.derivedId("sxb-termination-budget-v1", "v1");
      String planId =
          SettlementHashV1.derivedId(
              "termination-execution-plan", eventId + "|" + record.recordId() + "|1");
      plan =
          new TerminationExecutionPlanV1(
              planId,
              planId,
              1,
              record,
              feePolicy,
              "sxb-termination-budget-v1",
              1,
              budgetHash,
              LEDGER_TICK,
              LEDGER_TICK);
      marketEvidenceHash = marketEvidenceHash();
      String quoteIdentity =
          plan.planId() + "|" + plan.planHash() + "|" + ACCOUNT + "|" + DAY + "|" + LEDGER_TICK;
      String quoteId = SettlementHashV1.derivedId("termination-liquidity-quote", quoteIdentity);
      String quoteKey =
          SettlementHashV1.derivedId("termination-liquidity-quote-idem", quoteIdentity);
      String liquidityHash = SettlementHashV1.derivedId("sxb-termination-liquidity-v1", "v1");
      quote =
          new TerminationLiquidityQuoteV1(
              quoteId,
              quoteKey,
              plan.planId(),
              plan.planHash(),
              ACCOUNT,
              instrumentId,
              event.eventId(),
              event.eventHash(),
              record.recordId(),
              record.recordSeriesId(),
              record.recordVersion(),
              record.recordHash(),
              record.gameDay(),
              record.collectionEndGameDay(),
              record.sampleWindowHash(),
              record.stateGeneration(),
              DAY,
              LEDGER_TICK,
              marketEvidenceHash,
              Money.ofMinorUnits(Long.MAX_VALUE),
              Money.ofMinorUnits(Long.MAX_VALUE),
              plan.feePolicyHash(),
              plan.feePolicyVersion(),
              plan.settlementFeeRate(),
              plan.fixedFee(),
              plan.explicitTerminationHaircut(),
              plan.settlementMode(),
              plan.settlementQueuePolicyVersion(),
              plan.settlementBudgetPolicyHash(),
              1,
              liquidityHash,
              LEDGER_TICK + 100L,
              TerminationLiquidityQuoteStatusV1.CERTIFIED,
              "NONE");
      command =
          new TerminationSettlementCommandV1(
              KEY,
              ACCOUNT,
              companyId,
              instrumentId,
              plan.planId(),
              quote.quoteId(),
              quote.quoteHash(),
              companyState.stateHash(),
              marketEvidenceHash,
              new GenerationId(GENERATION),
              DAY,
              LEDGER_TICK);
      String identityHash =
          SettlementHashV1.terminationBatchIdentityHash(
              plan.reference(), record, ACCOUNT, 1, marketEvidenceHash, LEDGER_TICK);
      String queueId =
          SettlementHashV1.derivedId("termination-execution-queue", plan.planId() + "|" + ACCOUNT);
      String batchId =
          SettlementHashV1.derivedId(
              "termination-execution-batch", plan.planId() + "|" + ACCOUNT + "|1");
      String suffix = identityHash + "|v1";
      String cashflowId = SettlementHashV1.derivedId("termination-cashflow", suffix);
      String ledgerId = SettlementHashV1.derivedId("termination-ledger-transaction", suffix);
      LedgerTransaction ledgerTransaction =
          new LedgerTransaction(
              ledgerId,
              ACCOUNT,
              ledgerId,
              LEDGER_TICK,
              LedgerTransactionKind.TERMINATION_SETTLEMENT,
              LedgerStatus.COMMITTED,
              event.eventId(),
              "sector_bourse.termination-batch/" + identityHash + "/v1",
              identityHash,
              1,
              Arrays.asList(
                  new LedgerPosting(
                      AccountCode.CASH_FREE,
                      Money.ofMinorUnits(500_000L),
                      Money.zero(),
                      instrumentId,
                      0L,
                      identityHash,
                      1,
                      null),
                  new LedgerPosting(
                      AccountCode.LONG_POSITION,
                      Money.zero(),
                      Money.ofMinorUnits(400_000L),
                      instrumentId,
                      5L,
                      identityHash,
                      1,
                      null),
                  new LedgerPosting(
                      AccountCode.REALIZED_PNL,
                      Money.zero(),
                      Money.ofMinorUnits(100_000L),
                      instrumentId,
                      0L,
                      identityHash,
                      1,
                      null)));
      cashflow =
          new SettlementCashflowV1(
              cashflowId,
              cashflowId,
              identityHash,
              plan.reference(),
              record,
              quote,
              ACCOUNT,
              1,
              1,
              DAY,
              LEDGER_TICK,
              Quantity.ofUnits(5L),
              Price.ofRaw(100_000L),
              Money.ofMinorUnits(500_000L),
              Money.zero(),
              Money.ofMinorUnits(500_000L),
              Money.ofMinorUnits(400_000L),
              Money.zero(),
              Money.zero(),
              Money.zero(),
              1L,
              repeat('1'),
              2L,
              repeat('2'),
              ledgerTransaction);
      batch =
          new TerminationExecutionBatchV1(
              batchId,
              plan.reference(),
              quote,
              ACCOUNT,
              1,
              DAY,
              LEDGER_TICK,
              marketEvidenceHash,
              identityHash,
              Quantity.ofUnits(5L),
              Money.ofMinorUnits(500_000L),
              Price.ofRaw(100_000L),
              1,
              cashflow.cashflowPayloadHash(),
              cashflow.cashflowId(),
              ledgerId,
              batchId,
              TerminationExecutionBatchStatusV1.COMMITTED);
      queue =
          new TerminationExecutionQueueV1(
              queueId,
              plan.reference(),
              ACCOUNT,
              record,
              LEDGER_TICK,
              LEDGER_TICK,
              Quantity.ofUnits(5L),
              Quantity.ofUnits(5L),
              Quantity.ofUnits(0L),
              2,
              1,
              quote.quoteId(),
              TerminationQueueStatusV1.SETTLED);
      quoteJson = quoteJson(quote);
      commandJson = commandJson(command);
      appliedResultJson =
          "{\"status\":\"APPLIED\",\"batch_id\":\""
              + batch.batchId()
              + "\",\"cashflow_id\":\""
              + cashflow.cashflowId()
              + "\",\"queue_id\":\""
              + queue.queueId()
              + "\",\"reason_code\":null,\"recovery_evidence\":null}";
      batchJson = batchJson(batch, identityHash);
      cashflowJson = cashflowJson(cashflow, identityHash, ledgerTransaction);
      queueJson = queueJson(queue);
    }

    private String eventWire() {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("eventId", event.eventId());
      value.put("idempotencyKey", event.idempotencyKey());
      value.put("companyId", event.companyId());
      value.put("instrumentId", event.instrumentId());
      value.put("kind", event.kind().name());
      value.put("gameDay", Long.valueOf(event.gameDay()));
      value.put("companyStateHash", event.companyStateHash());
      value.put("sourceEvidenceHash", event.sourceEvidenceHash());
      value.put("feePolicyHash", event.feePolicyHash());
      value.put("terminationFeeMinorUnits", Long.valueOf(event.terminationFee().minorUnits()));
      value.put("eventHash", event.eventHash());
      return json(value);
    }

    private String priceRecordWire() {
      return priceRecordWire(record);
    }

    private String deferredRecordWire() {
      List<TerminationPriceSampleV1> empty = Collections.emptyList();
      String sampleWindowHash = SettlementHashV1.recomputeSampleWindowHash(empty, DAY, pricePolicy);
      String seriesId =
          SettlementHashV1.derivedId(
              "termination-price-series",
              instrumentId
                  + "|"
                  + event.eventId()
                  + "|"
                  + DAY
                  + "|"
                  + pricePolicy.policyId()
                  + "|"
                  + pricePolicy.policyVersion());
      String recordId = SettlementHashV1.derivedId("termination-price-record", seriesId + "|v1");
      TerminationPriceRecordV1 deferred =
          new TerminationPriceRecordV1(
              seriesId,
              1,
              recordId,
              seriesId + "|v1",
              instrumentId,
              event.eventId(),
              TerminationKindV1.STOCK_DELIST,
              TerminationValueKindV1.OFFICIAL_CLOSE,
              DAY,
              DAY,
              pricePolicy.targetWindowDays(),
              pricePolicy.minimumCertifiedDays(),
              pricePolicy.maxLatestSnapshotAgeDays(),
              pricePolicy.maxDeferredCollectionDays(),
              pricePolicy.priceQuantum(),
              pricePolicy.policyId(),
              pricePolicy.policyVersion(),
              pricePolicy.policyHash(),
              pricePolicy.algorithmVersion(),
              pricePolicy.medianRule(),
              empty,
              sampleWindowHash,
              null,
              null,
              LEDGER_TICK,
              TerminationPriceStatusV1.DEFERRED,
              TerminationPriceReasonCodeV1.SAMPLE_INSUFFICIENT,
              null,
              LEDGER_TICK,
              -1L);
      return priceRecordWire(deferred);
    }

    private String planWire() {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("plan_id", plan.planId());
      value.put("idempotency_key", plan.idempotencyKey());
      value.put("plan_policy_version", Long.valueOf(plan.planPolicyVersion()));
      value.put("termination_price_record_id", plan.terminationPriceRecordId());
      value.put("fee_policy_id", plan.feePolicyId());
      value.put("fee_policy_version", Long.valueOf(plan.feePolicyVersion()));
      value.put("fee_policy_hash", plan.feePolicyHash());
      value.put("settlement_fee_rate_ppm", Long.valueOf(plan.settlementFeeRate().ppm()));
      value.put("fixed_fee_minor_units", Long.valueOf(plan.fixedFee().minorUnits()));
      value.put(
          "explicit_haircut_minor_units",
          Long.valueOf(plan.explicitTerminationHaircut().minorUnits()));
      value.put("settlement_budget_policy_id", plan.settlementBudgetPolicyId());
      value.put(
          "settlement_queue_policy_version", Long.valueOf(plan.settlementQueuePolicyVersion()));
      value.put("settlement_budget_policy_hash", plan.settlementBudgetPolicyHash());
      value.put("issued_tick", Long.valueOf(plan.issuedTick()));
      value.put("state_generation", Long.valueOf(plan.stateGeneration()));
      value.put("plan_hash", plan.planHash());
      return json(value);
    }

    private static String priceRecordWire(TerminationPriceRecordV1 value) {
      Map<String, Object> record = new LinkedHashMap<String, Object>();
      record.put("record_series_id", value.recordSeriesId());
      record.put("record_version", Long.valueOf(value.recordVersion()));
      record.put("record_id", value.recordId());
      record.put("idempotency_key", value.idempotencyKey());
      record.put("instrument_id", value.instrumentId());
      record.put("termination_event_id", value.terminationEventId());
      record.put("termination_kind", value.terminationKind().name());
      record.put("value_kind", value.valueKind().name());
      record.put("game_day", Long.valueOf(value.gameDay()));
      record.put("collection_end_game_day", Long.valueOf(value.collectionEndGameDay()));
      record.put("target_window_days", Long.valueOf(value.targetWindowDays()));
      record.put("minimum_certified_days", Long.valueOf(value.minimumCertifiedDays()));
      record.put("max_latest_snapshot_age_days", Long.valueOf(value.maxLatestSnapshotAgeDays()));
      record.put("max_deferred_collection_days", Long.valueOf(value.maxDeferredCollectionDays()));
      record.put("price_quantum_raw", Long.valueOf(value.priceQuantum().raw()));
      record.put("policy_id", value.policyId());
      record.put("policy_version", Long.valueOf(value.policyVersion()));
      record.put("policy_hash", value.policyHash());
      record.put("algorithm_version", value.algorithmVersion());
      record.put("median_rule", value.medianRule().name());
      List<Map<String, Object>> samples = new ArrayList<Map<String, Object>>();
      for (TerminationPriceSampleV1 sample : value.selectedSamples()) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("snapshot_id", sample.snapshotId());
        item.put("game_day", Long.valueOf(sample.gameDay()));
        item.put("raw_value", Long.valueOf(sample.rawValue().raw()));
        item.put("adjusted_value", Long.valueOf(sample.adjustedValue().raw()));
        item.put("effective_weight_ppm", Long.valueOf(sample.effectiveWeight().ppm()));
        item.put("source_hash", sample.sourceHash());
        item.put("certification_status", sample.certificationStatus().name());
        samples.add(item);
      }
      record.put("samples", samples);
      record.put("sample_window_hash", value.sampleWindowHash());
      record.put(
          "certified_median_raw",
          value.certifiedMedian().isPresent()
              ? Long.valueOf(value.certifiedMedian().get().raw())
              : null);
      record.put(
          "reference_basis",
          value.referenceBasis().isPresent() ? value.referenceBasis().get().name() : null);
      record.put("state_generation", Long.valueOf(value.stateGeneration()));
      record.put("status", value.status().name());
      record.put("reason_code", value.reasonCode().name());
      record.put("supersedes_record_id", value.supersedesRecordId().orElse(null));
      record.put("created_tick", Long.valueOf(value.createdTick()));
      record.put(
          "certified_tick",
          value.certifiedTick().isPresent()
              ? Long.valueOf(value.certifiedTick().getAsLong())
              : null);
      record.put("record_hash", value.recordHash());
      return json(record);
    }

    private static String quoteJson(TerminationLiquidityQuoteV1 quote) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("quote_id", quote.quoteId());
      value.put("idempotency_key", quote.idempotencyKey());
      value.put("plan_id", quote.planId());
      value.put("plan_hash", quote.planHash());
      value.put("account_id", quote.accountId());
      value.put("instrument_id", quote.instrumentId());
      value.put("termination_event_id", quote.terminationEventId());
      value.put("termination_event_hash", quote.terminationEventHash());
      value.put("termination_price_record_id", quote.terminationPriceRecordId());
      value.put("record_series_id", quote.recordSeriesId());
      value.put("record_version", Long.valueOf(quote.recordVersion()));
      value.put("record_hash", quote.recordHash());
      value.put("game_day", Long.valueOf(quote.gameDay()));
      value.put("collection_end_game_day", Long.valueOf(quote.collectionEndGameDay()));
      value.put("sample_window_hash", quote.sampleWindowHash());
      value.put("record_state_generation", Long.valueOf(quote.recordStateGeneration()));
      value.put("settlement_game_day", Long.valueOf(quote.settlementGameDay()));
      value.put("state_generation", Long.valueOf(quote.stateGeneration()));
      value.put("market_evidence_hash", quote.marketEvidenceHash());
      value.put("notional_budget_minor_units", Long.valueOf(quote.notionalBudget().minorUnits()));
      value.put(
          "remaining_daily_notional_minor_units",
          Long.valueOf(quote.remainingDailyNotional().minorUnits()));
      value.put("fee_policy_hash", quote.feePolicyHash());
      value.put("fee_policy_version", Long.valueOf(quote.feePolicyVersion()));
      value.put("settlement_fee_rate_ppm", Long.valueOf(quote.settlementFeeRate().ppm()));
      value.put("fixed_fee_minor_units", Long.valueOf(quote.fixedFee().minorUnits()));
      value.put(
          "explicit_haircut_minor_units",
          Long.valueOf(quote.explicitTerminationHaircut().minorUnits()));
      value.put("settlement_mode", quote.settlementMode().name());
      value.put("budget_policy_version", Long.valueOf(quote.budgetPolicyVersion()));
      value.put("budget_policy_hash", quote.budgetPolicyHash());
      value.put("liquidity_policy_version", Long.valueOf(quote.liquidityPolicyVersion()));
      value.put("liquidity_policy_hash", quote.liquidityPolicyHash());
      value.put("expires_at_tick", Long.valueOf(quote.expiresAtTick()));
      value.put("status", quote.status().name());
      value.put("reason_code", quote.reasonCode());
      value.put("quote_hash", quote.quoteHash());
      return json(value);
    }

    private static String commandJson(TerminationSettlementCommandV1 command) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("idempotency_key", command.idempotencyKey());
      value.put("account_id", command.accountId());
      value.put("company_id", command.companyId());
      value.put("instrument_id", command.instrumentId());
      value.put("plan_id", command.planId());
      value.put("quote_id", command.quoteId());
      value.put("quote_hash", command.quoteHash());
      value.put("expected_company_state_hash", command.expectedCompanyStateHash());
      value.put("expected_market_evidence_hash", command.expectedMarketEvidenceHash());
      value.put("expected_generation_id", command.expectedGenerationId().value());
      value.put("settlement_game_day", Long.valueOf(command.settlementGameDay()));
      value.put("state_generation", Long.valueOf(command.stateGeneration()));
      value.put("command_hash", command.commandHash());
      return json(value);
    }

    private static String batchJson(TerminationExecutionBatchV1 batch, String identityHash) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("batch_id", batch.batchId());
      value.put("plan_id", batch.plan().planId());
      value.put("quote_id", batch.quoteId());
      value.put("quote_hash", batch.quoteHash());
      value.put("account_id", batch.accountId());
      value.put("batch_sequence", Long.valueOf(batch.batchSequence()));
      value.put("settlement_game_day", Long.valueOf(batch.settlementGameDay()));
      value.put("state_generation", Long.valueOf(batch.stateGeneration()));
      value.put("market_evidence_hash", batch.marketEvidenceHash());
      value.put("termination_batch_identity_hash", identityHash);
      value.put("batch_quantity_units", Long.valueOf(batch.batchQuantity().units()));
      value.put("batch_notional_minor_units", Long.valueOf(batch.batchNotional().minorUnits()));
      value.put("reference_price_raw", Long.valueOf(batch.referencePrice().raw()));
      value.put("cashflow_version", Long.valueOf(batch.cashflowVersion()));
      value.put("cashflow_payload_hash", batch.cashflowPayloadHash());
      value.put("settlement_cashflow_id", batch.settlementCashflowId());
      value.put("ledger_transaction_id", batch.ledgerTransactionId());
      value.put("idempotency_key", batch.idempotencyKey());
      value.put("status", batch.status().name());
      value.put("batch_hash", batch.batchHash());
      return json(value);
    }

    private static String cashflowJson(
        SettlementCashflowV1 cashflow, String identityHash, LedgerTransaction ledgerTransaction) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("cashflow_id", cashflow.cashflowId());
      value.put("idempotency_key", cashflow.idempotencyKey());
      value.put("plan_id", cashflow.planId());
      value.put("quote_id", cashflow.quoteId());
      value.put("account_id", cashflow.accountId());
      value.put("termination_price_record_id", cashflow.terminationPriceRecordId());
      value.put("plan_hash", cashflow.planHash());
      value.put("quote_hash", cashflow.quoteHash());
      value.put("termination_batch_identity_hash", identityHash);
      value.put("batch_sequence", Long.valueOf(cashflow.batchSequence()));
      value.put("cashflow_version", Long.valueOf(cashflow.cashflowVersion()));
      value.put("settlement_game_day", Long.valueOf(cashflow.settlementGameDay()));
      value.put("state_generation", Long.valueOf(cashflow.stateGeneration()));
      value.put("settled_quantity_units", Long.valueOf(cashflow.settledQuantity().units()));
      value.put("reference_price_raw", Long.valueOf(cashflow.referencePrice().raw()));
      value.put("gross_notional_minor_units", Long.valueOf(cashflow.grossNotional().minorUnits()));
      value.put(
          "explicit_haircut_minor_units", Long.valueOf(cashflow.explicitHaircut().minorUnits()));
      value.put("gross_cashflow_minor_units", Long.valueOf(cashflow.grossCashflow().minorUnits()));
      value.put(
          "carrying_amount_minor_units", Long.valueOf(cashflow.carryingAmount().minorUnits()));
      value.put(
          "termination_fee_minor_units", Long.valueOf(cashflow.terminationFee().minorUnits()));
      value.put("cash_decrease_minor_units", Long.valueOf(cashflow.cashDecrease().minorUnits()));
      value.put("debt_increase_minor_units", Long.valueOf(cashflow.debtIncrease().minorUnits()));
      value.put("before_position_version", Long.valueOf(cashflow.beforePositionVersion()));
      value.put("before_position_hash", cashflow.beforePositionHash());
      value.put("after_position_version", Long.valueOf(cashflow.afterPositionVersion()));
      value.put("after_position_hash", cashflow.afterPositionHash());
      value.put("ledger_transaction", ledgerTransactionJson(ledgerTransaction));
      value.put("cashflow_payload_hash", cashflow.cashflowPayloadHash());
      return json(value);
    }

    private static String queueJson(TerminationExecutionQueueV1 queue) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("queue_id", queue.queueId());
      value.put("plan_id", queue.plan().planId());
      value.put("account_id", queue.accountId());
      value.put("price_record_id", queue.priceRecordId());
      value.put("last_quote_state_generation", Long.valueOf(queue.lastQuoteStateGeneration()));
      value.put(
          "last_committed_state_generation", Long.valueOf(queue.lastCommittedStateGeneration()));
      value.put(
          "pre_settlement_remaining_units", Long.valueOf(queue.preSettlementRemaining().units()));
      value.put("settled_quantity_units", Long.valueOf(queue.settledQuantity().units()));
      value.put("remaining_quantity_units", Long.valueOf(queue.remainingQuantity().units()));
      value.put("next_batch_sequence", Long.valueOf(queue.nextBatchSequence()));
      value.put("last_committed_batch_sequence", Long.valueOf(queue.lastCommittedBatchSequence()));
      value.put("last_quote_id", queue.lastQuoteId().orElse(null));
      value.put("status", queue.status().name());
      value.put("queue_hash", queue.queueHash());
      return json(value);
    }

    private static String ledgerTransactionJson(LedgerTransaction transaction) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("transaction_id", transaction.transactionId());
      value.put("account_id", transaction.accountId());
      value.put("idempotency_key", transaction.idempotencyKey());
      value.put("tick", Long.valueOf(transaction.tick()));
      value.put("kind", transaction.kind().name());
      value.put("status", transaction.status().name());
      value.put("source_event_id", transaction.sourceEventId().orElse(null));
      value.put("source_business_key", transaction.sourceBusinessKey().orElse(null));
      value.put(
          "termination_batch_identity_hash",
          transaction.terminationBatchIdentityHash().orElse(null));
      value.put(
          "settlement_cashflow_version",
          transaction.settlementCashflowVersion().isPresent()
              ? Long.valueOf(transaction.settlementCashflowVersion().getAsInt())
              : null);
      List<Map<String, Object>> postings = new ArrayList<Map<String, Object>>();
      for (LedgerPosting posting : transaction.postings()) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("account_code", posting.accountCode().name());
        item.put("debit_minor_units", Long.valueOf(posting.debit().minorUnits()));
        item.put("credit_minor_units", Long.valueOf(posting.credit().minorUnits()));
        item.put("instrument_id", posting.instrumentId().orElse(null));
        item.put(
            "quantity_units",
            posting.quantity().isPresent() ? Long.valueOf(posting.quantity().getAsLong()) : null);
        item.put(
            "termination_batch_identity_hash", posting.terminationBatchIdentityHash().orElse(null));
        item.put(
            "settlement_cashflow_version",
            posting.settlementCashflowVersion().isPresent()
                ? Long.valueOf(posting.settlementCashflowVersion().getAsInt())
                : null);
        item.put("memo_key", posting.memoKey().orElse(null));
        postings.add(item);
      }
      value.put("postings", postings);
      return json(value);
    }

    /** 构造与 Rust ABI 同形的 typed ledger transaction 对象，金额使用 minor units、数量使用 units。 */
    private static Map<String, Object> ledgerTransactionWire(LedgerTransaction transaction) {
      Map<String, Object> value = new LinkedHashMap<String, Object>();
      value.put("transactionId", transaction.transactionId());
      value.put("accountId", transaction.accountId());
      value.put("idempotencyKey", transaction.idempotencyKey());
      value.put("tick", Long.valueOf(transaction.tick()));
      value.put("kind", transaction.kind().name());
      value.put("status", transaction.status().name());
      value.put("sourceEventId", transaction.sourceEventId().orElse(null));
      value.put("sourceBusinessKey", transaction.sourceBusinessKey().orElse(null));
      value.put(
          "terminationBatchIdentityHash", transaction.terminationBatchIdentityHash().orElse(null));
      value.put(
          "settlementCashflowVersion",
          transaction.settlementCashflowVersion().isPresent()
              ? Long.valueOf(transaction.settlementCashflowVersion().getAsInt())
              : null);
      List<Map<String, Object>> postings = new ArrayList<Map<String, Object>>();
      for (LedgerPosting posting : transaction.postings()) {
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("accountCode", posting.accountCode().name());
        item.put("debitMinorUnits", Long.valueOf(posting.debit().minorUnits()));
        item.put("creditMinorUnits", Long.valueOf(posting.credit().minorUnits()));
        item.put("instrumentId", posting.instrumentId().orElse(null));
        item.put(
            "quantityUnits",
            posting.quantity().isPresent() ? Long.valueOf(posting.quantity().getAsLong()) : null);
        item.put(
            "terminationBatchIdentityHash", posting.terminationBatchIdentityHash().orElse(null));
        item.put(
            "settlementCashflowVersion",
            posting.settlementCashflowVersion().isPresent()
                ? Long.valueOf(posting.settlementCashflowVersion().getAsInt())
                : null);
        item.put("memoKey", posting.memoKey().orElse(null));
        postings.add(item);
      }
      value.put("postings", postings);
      return value;
    }

    private static CompanyLifecycleStateV1 companyState(InstrumentLifecycle lifecycle) {
      CompanyIdentityV1 identity =
          new CompanyIdentityV1(
              CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
              "hegemony",
              "core",
              Optional.<String>empty(),
              1L,
              "company.hegemony.core");
      CompanyMarketObservationV1 observation =
          new CompanyMarketObservationV1(
              "market-a",
              "instance-a",
              repeat('a'),
              Optional.of("hegemony"),
              CompanyMarketOwnership.NPC,
              CompanyMarketVisibility.VISIBLE,
              "core",
              true,
              RatePpm.ofUnitInterval(1_000_000L),
              100L,
              100L,
              true,
              true,
              1L,
              false);
      return new CompanyLifecycleStateV1(
          identity,
          MarketExistence.PRESENT,
          ObservationQuality.VALID,
          HistoryMaturity.MATURE,
          OwnershipReview.NONE,
          lifecycle,
          false,
          2L,
          2,
          2,
          0,
          0,
          0,
          0,
          DAY,
          Optional.of(repeat('b')),
          repeat('c'),
          repeat('d'),
          RatePpm.ofUnitInterval(1_000_000L),
          100L,
          100L,
          Collections.singletonList("market-a"),
          Collections.singletonList(observation),
          Collections.emptySet(),
          Collections.emptySet(),
          repeat('f'));
    }

    private CompanyTerminationEventV1 terminationEvent(
        String eventId, String eventKey, String companyStateHash) {
      CompanyTerminationEventV1 unsigned =
          new CompanyTerminationEventV1(
              eventId,
              eventKey,
              companyId,
              instrumentId,
              TerminationKindV1.STOCK_DELIST,
              DAY,
              companyStateHash,
              companyStateHash,
              feePolicy.feePolicyHash(),
              feePolicy.fixedFee(),
              repeat('0'));
      return new CompanyTerminationEventV1(
          eventId,
          eventKey,
          companyId,
          instrumentId,
          TerminationKindV1.STOCK_DELIST,
          DAY,
          companyStateHash,
          companyStateHash,
          feePolicy.feePolicyHash(),
          feePolicy.fixedFee(),
          SettlementHashV1.recomputeEventHash(unsigned));
    }

    private TerminationPriceRecordV1 certifiedRecord(
        CompanyTerminationEventV1 event,
        TerminationReferencePricePolicyV1 policy,
        TerminationFeePolicyV1 feePolicy) {
      List<TerminationPriceSampleV1> samples = new ArrayList<TerminationPriceSampleV1>();
      for (long day = 3L; day <= 12L; day++) {
        samples.add(
            new TerminationPriceSampleV1(
                "close-" + day,
                day,
                Price.ofRaw(100_000L),
                Price.ofRaw(100_000L),
                RatePpm.ofUnitInterval(1_000_000L),
                shaHex(day),
                TerminationPriceSampleStatusV1.CERTIFIED));
      }
      String sampleWindowHash = SettlementHashV1.recomputeSampleWindowHash(samples, DAY, policy);
      String seriesId =
          SettlementHashV1.derivedId(
              "termination-price-series",
              instrumentId
                  + "|"
                  + event.eventId()
                  + "|"
                  + DAY
                  + "|"
                  + policy.policyId()
                  + "|"
                  + policy.policyVersion());
      String idempotency = seriesId + "|v1";
      String recordId = SettlementHashV1.derivedId("termination-price-record", idempotency);
      return new TerminationPriceRecordV1(
          seriesId,
          1,
          recordId,
          idempotency,
          instrumentId,
          event.eventId(),
          TerminationKindV1.STOCK_DELIST,
          TerminationValueKindV1.OFFICIAL_CLOSE,
          DAY,
          DAY,
          policy.targetWindowDays(),
          policy.minimumCertifiedDays(),
          policy.maxLatestSnapshotAgeDays(),
          policy.maxDeferredCollectionDays(),
          policy.priceQuantum(),
          policy.policyId(),
          policy.policyVersion(),
          policy.policyHash(),
          policy.algorithmVersion(),
          policy.medianRule(),
          samples,
          sampleWindowHash,
          Price.ofRaw(100_000L),
          TerminationReferenceBasisV1.OBSERVED_WINDOW,
          LEDGER_TICK,
          TerminationPriceStatusV1.CERTIFIED,
          TerminationPriceReasonCodeV1.CERTIFIED,
          null,
          LEDGER_TICK,
          LEDGER_TICK);
    }

    private static String marketEvidenceHash() {
      MessageDigest digest = sha256();
      updateDigest(digest, "COMMITTED_MARKET_CLOCK_V1");
      updateDigest(digest, Long.toString(LEDGER_TICK));
      updateDigest(digest, Long.toString(DAY));
      updateDigest(digest, "1");
      updateDigest(
          digest,
          EquityInstrumentIdentityV1.forCompanyId(
              new CompanyIdentityV1(
                      CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
                      "hegemony",
                      "core",
                      Optional.<String>empty(),
                      1L,
                      "company.hegemony.core")
                  .companyId()));
      updateDigest(digest, MARKET_QUOTE_HASH);
      return hex(digest.digest());
    }
  }

  private static String stateHash(long sequence) {
    return String.format("%064x", Long.valueOf(sequence + 1L));
  }

  private static String shaHex(long value) {
    return String.format("%064x", Long.valueOf(value + 100L));
  }

  private static String repeat(char value) {
    char[] characters = new char[64];
    Arrays.fill(characters, value);
    return new String(characters);
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException(failure);
    }
  }

  private static void updateDigest(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String hex(byte[] bytes) {
    StringBuilder result = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
      result.append(Character.forDigit(value & 0x0f, 16));
    }
    return result.toString();
  }

  private static String json(Object value) {
    StringBuilder result = new StringBuilder();
    appendJson(result, value);
    return result.toString();
  }

  private static void appendJson(StringBuilder target, Object value) {
    if (value == null) {
      target.append("null");
    } else if (value instanceof String) {
      appendJsonString(target, (String) value);
    } else if (value instanceof Boolean || value instanceof Long || value instanceof Integer) {
      target.append(value);
    } else if (value instanceof Map) {
      target.append('{');
      boolean first = true;
      for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
        if (!first) {
          target.append(',');
        }
        first = false;
        appendJsonString(target, (String) entry.getKey());
        target.append(':');
        appendJson(target, entry.getValue());
      }
      target.append('}');
    } else if (value instanceof List) {
      target.append('[');
      List<?> values = (List<?>) value;
      for (int index = 0; index < values.size(); index++) {
        if (index > 0) {
          target.append(',');
        }
        appendJson(target, values.get(index));
      }
      target.append(']');
    } else {
      throw new IllegalArgumentException("unsupported JSON value " + value.getClass());
    }
  }

  private static void appendJsonString(StringBuilder target, String value) {
    target.append('"');
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      switch (current) {
        case '"':
          target.append("\\\"");
          break;
        case '\\':
          target.append("\\\\");
          break;
        case '\b':
          target.append("\\b");
          break;
        case '\f':
          target.append("\\f");
          break;
        case '\n':
          target.append("\\n");
          break;
        case '\r':
          target.append("\\r");
          break;
        case '\t':
          target.append("\\t");
          break;
        default:
          if (current < 0x20) {
            target.append(String.format("\\u%04x", Integer.valueOf(current)));
          } else {
            target.append(current);
          }
          break;
      }
    }
    target.append('"');
  }
}
