/*
 * 测试职责：以包内 fake LiveRuntimeClientV1.Transport 覆盖 ABI114/115/120/121 核心路径、
 * 同一 observation/fence 闭合、公司/新闻/停产投影、关闭句柄与非法响应拒绝。
 * 边界：标准 test source set 只加载已编译适配器类并注入内存 transport，不加载 DLL。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.CompanyLifecycleSnapshotCodec;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeCompositionIdentityV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeReadSnapshotV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeComponentV1;
import org.sectorbourse.bootstrap.runtime.SessionRuntimeIdentityV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleHashV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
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
import org.sectorbourse.contracts.economy.IndustryDisruptionFacilityEvidenceV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionLedgerSnapshotV1;
import org.sectorbourse.contracts.equity.EquityInstrumentIdentityV1;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.runtime.MarketDayOpenSourceV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;

class RustHostRuntimeCoreContractTest {
  private static final String GENERATION = "0000000001";
  private static final String OBS_HASH = repeat('1');
  private static final String RESTORED_HASH = repeat('2');
  private static final String RUNTIME_HASH = repeat('b');
  private static final String MARKET_HASH = repeat('3');
  private static final String CLOCK_HASH = repeat('4');
  private static final String BOOTSTRAP_HASH = repeat('5');
  private static final String COMPOSITION_HASH = repeat('6');
  private static final String COMPANY_DAY_HASH = repeat('8');
  private static final String SNAPSHOT_PREFIX = "SXB1:";
  private static final String SNAPSHOT_KEY = "sector_bourse.save";
  private static final String BUILD_ID = "sector-bourse-core-0.1.0-committed-snapshot-v1";
  private static final long STATE_LEN = 4_096L;
  private static final long COMPRESSED_LEN = 512L;
  private static final long ENVELOPE_LEN = COMPRESSED_LEN + 102L + BUILD_ID.length() + 32L;
  private static final String SNAPSHOT_TEXT =
      SNAPSHOT_PREFIX + Base64.getEncoder().encodeToString(new byte[(int) ENVELOPE_LEN]);
  private static final String STATE_SHA = repeat('c');
  private static final String COMPRESSED_SHA = repeat('d');

  private static URLClassLoader adapterLoader;
  private static Class<?> clientClass;
  private static Class<?> transportClass;
  private static Class<?> cashClass;
  private static Class<?> authorityClass;
  private static Class<?> sessionClass;

  @BeforeAll
  static void loadCompiledAdapter() throws Exception {
    Path output = Paths.get("build", "classes", "java", "starsectorAdapter").toAbsolutePath();
    Assumptions.assumeTrue(
        Files.isDirectory(output), "run compileStarsectorAdapterJava before this contract test");
    adapterLoader = openAdapterLoader(output);
    clientClass = load("LiveRuntimeClientV1");
    transportClass = Class.forName(clientClass.getName() + "$Transport", false, adapterLoader);
    cashClass = load("RustAuthoritativeCashSessionV1");
    authorityClass = load("RustTradingAuthorityV1");
    sessionClass = load("RustTradingRuntimeSessionV1");
  }

  @AfterAll
  static void closeLoader() throws IOException {
    if (adapterLoader != null) {
      adapterLoader.close();
    }
  }

  @Test
  void abi114BootstrapUsesOneHandleAndReadsAbi122CommittedSnapshot() throws Exception {
    Fixture fixture = Fixture.create(41L, 0L, OBS_HASH, "AVAILABLE");
    TransportScript script = new TransportScript(fixture);
    Object authority = bootstrapAuthority(fixture, script, GenerationId.of(1L));

    assertEquals(1, script.bootstrapCalls);
    assertEquals(0, script.initializeCalls);
    assertEquals(0, script.legacyRestoreCalls);
    assertEquals(1, script.hostSnapshotCalls);
    assertEquals(0, script.snapshotCalls);
    assertEquals(0, script.legacyHostViewCalls);
    assertEquals(41L, script.lastHostSnapshotHandleId);
    assertTrue(
        script.lastHostSnapshotRequest.contains("\"expectedGeneration\":\"" + GENERATION + "\""));
    assertTrue(script.lastHostSnapshotRequest.contains("\"expectedSequence\":0"));
    assertTrue(
        script.lastHostSnapshotRequest.contains("\"riskPolicyId\":\"stock-risk-retail-2x-v1\""));

    Object trading = call(authority, "tradingSession");
    CoreSessionRuntimeReadSnapshotV1 snapshot =
        (CoreSessionRuntimeReadSnapshotV1)
            call(trading, "readSnapshot", String.class, fixture.accountId);
    assertEquals(GENERATION, snapshot.identity().generationId().value());
    assertTrue(snapshot.marketStates().containsKey(fixture.instrumentId));
    FillStagedCommitMarketStateV1 market = snapshot.marketStates().get(fixture.instrumentId);
    assertEquals("open-input", market.snapshot().participantOpenInputId());
    assertEquals(repeat('e'), market.snapshot().participantOpenInputHash());
    assertEquals("liquidity-input", market.snapshot().participantLiquidityInputId());
    assertEquals(repeat('f'), market.snapshot().participantLiquidityInputHash());
    assertEquals(OBS_HASH, snapshot.account().ledgerHash());

    Object company = call(trading, "companyForInstrument", String.class, fixture.instrumentId);
    assertTrue(((Optional<?>) company).isPresent());
    Object news = call(trading, "companyNewsArchive");
    CompanyNewsArchiveSnapshotV1 archive =
        (CompanyNewsArchiveSnapshotV1) ((Optional<?>) news).get();
    assertEquals(1, archive.entryCount());
    assertEquals(
        CompanyLifecycleReasonCodeV1.COMPANY_REGISTERED,
        archive.entries().get(0).lifecycleReason().get());
    Object industry = call(trading, "industryDisruptionLedger");
    IndustryDisruptionLedgerSnapshotV1 ledger =
        (IndustryDisruptionLedgerSnapshotV1) ((Optional<?>) industry).get();
    assertEquals(1, ledger.facilities().size());
    assertEquals("market-a:industry-a", ledger.facilities().get(0).facilityId());

    Object cash = call(authority, "cashSession");
    Object exported = call(cash, "exportCommittedSnapshot");
    assertEquals(1, script.exportCalls);
    assertEquals(SNAPSHOT_TEXT, call(exported, "singleKeySnapshot"));
    Object client = callDeclared(cash, "liveRuntimeClient");
    Field clientField = cashClass.getDeclaredField("client");
    clientField.setAccessible(true);
    assertSame(clientField.get(cash), client);

    call(authority, "close");
    call(authority, "close");
    assertEquals(1, script.closeCalls);
    assertEquals(41L, script.lastCloseHandleId);
    assertEquals(true, call(trading, "isClosed"));
  }

  @Test
  void abi121RestoreUsesSingleRawTextAndNeverCallsLegacyRestore() throws Exception {
    Fixture fixture = Fixture.create(52L, 17L, RESTORED_HASH, "AVAILABLE");
    TransportScript script = new TransportScript(fixture);
    SessionRuntimeIdentityV1 identity = identity(fixture.marketState, GenerationId.of(1L));
    Method factory =
        authorityClass.getDeclaredMethod(
            "restoreCommittedSnapshot",
            String.class,
            String.class,
            SessionRuntimeIdentityV1.class,
            String.class,
            MarketDayOpenSourceV1.class,
            transportClass);
    factory.setAccessible(true);
    Object authority =
        invoke(
            factory,
            null,
            SNAPSHOT_TEXT,
            fixture.accountId,
            identity,
            StockRiskPolicyV1.currentRetailDefault().policyId(),
            null,
            proxy(script));

    assertEquals(1, script.restoreCommittedCalls);
    assertEquals(0L, script.lastRestoreHandleId);
    assertEquals(SNAPSHOT_TEXT, script.lastRestoreSnapshot);
    assertEquals(0, script.initializeCalls);
    assertEquals(0, script.legacyRestoreCalls);
    assertEquals(0, script.bootstrapCalls);
    assertEquals(1, script.hostSnapshotCalls);
    assertEquals(0, script.snapshotCalls);
    assertEquals(RESTORED_HASH, call(call(authority, "observation"), "stateHash"));
    assertEquals(17L, call(call(authority, "observation"), "sequence"));
    call(authority, "close");
    assertEquals(1, script.closeCalls);
    assertEquals(52L, script.lastCloseHandleId);
  }

  @Test
  void malformedHostSnapshotFailsClosedAndClosesNewHandle() throws Exception {
    Fixture malformedMarket = Fixture.create(41L, 0L, OBS_HASH, "AVAILABLE");
    malformedMarket.hostSnapshotResponse =
        malformedMarket.hostSnapshotResponse.replace("\"market\":{", "\"marketMissing\":{");
    TransportScript malformedMarketScript = new TransportScript(malformedMarket);
    assertThrows(
        RuntimeException.class,
        () -> bootstrapAuthority(malformedMarket, malformedMarketScript, GenerationId.of(1L)));
    assertEquals(1, malformedMarketScript.closeCalls);
    assertEquals(41L, malformedMarketScript.lastCloseHandleId);

    Fixture missingField = Fixture.create(41L, 0L, OBS_HASH, "AVAILABLE");
    missingField.hostSnapshotResponse =
        missingField.hostSnapshotResponse.replace("\"revisionKey\":", "\"revisionKeyMissing\":");
    TransportScript missingFieldScript = new TransportScript(missingField);
    assertThrows(
        RuntimeException.class,
        () -> bootstrapAuthority(missingField, missingFieldScript, GenerationId.of(1L)));
    assertEquals(1, missingFieldScript.closeCalls);
  }

  @Test
  void generationIdentityMismatchIsRejected() throws Exception {
    Fixture fixture = Fixture.create(41L, 0L, OBS_HASH, "AVAILABLE");
    TransportScript script = new TransportScript(fixture);
    assertThrows(
        RuntimeException.class, () -> bootstrapAuthority(fixture, script, GenerationId.of(2L)));
    assertEquals(1, script.closeCalls);
    assertEquals(41L, script.lastCloseHandleId);
  }

  @Test
  void newCoreTypesHaveNoCoreSessionRuntimeFieldAndUseAbi122SessionBoundary() throws Exception {
    for (Class<?> type : new Class<?>[] {authorityClass, sessionClass, cashClass}) {
      for (Field field : type.getDeclaredFields()) {
        assertFalse(
            CoreSessionRuntime.class.getName().equals(field.getType().getName()),
            type.getSimpleName() + " still stores CoreSessionRuntime");
      }
    }
    assertNotNull(
        authorityClass.getDeclaredMethod(
            "bootstrapHostRuntimeClient",
            String.class,
            String.class,
            SessionRuntimeIdentityV1.class,
            String.class,
            MarketDayOpenSourceV1.class,
            transportClass));
    assertNotNull(
        authorityClass.getDeclaredMethod(
            "restoreCommittedSnapshot",
            String.class,
            String.class,
            SessionRuntimeIdentityV1.class,
            String.class,
            MarketDayOpenSourceV1.class,
            transportClass));
    assertNotNull(
        sessionClass.getDeclaredConstructor(
            cashClass, String.class, SessionRuntimeIdentityV1.class, String.class));
    for (String deleted :
        Arrays.asList(
            "RustCommittedMarketProjectionV1",
            "RustCompanyDayObservationSourceV1",
            "RustHostRuntimeCoreViewV1",
            "RustMarketStateDecoderV1",
            "RustMarketStateProjectionV1",
            "RustNpcTerminationHostV1")) {
      assertThrows(
          ClassNotFoundException.class,
          () -> load(deleted),
          deleted + " must remain deleted from the production adapter");
    }
  }

  private static Object bootstrapAuthority(
      Fixture fixture, TransportScript script, GenerationId generation) throws Exception {
    Method factory =
        authorityClass.getDeclaredMethod(
            "bootstrapHostRuntimeClient",
            String.class,
            String.class,
            SessionRuntimeIdentityV1.class,
            String.class,
            MarketDayOpenSourceV1.class,
            transportClass);
    factory.setAccessible(true);
    return invoke(
        factory,
        null,
        "{\"schemaVersion\":1,\"runtimeId\":\"runtime-a\"}",
        fixture.accountId,
        identity(fixture.marketState, generation),
        StockRiskPolicyV1.currentRetailDefault().policyId(),
        null,
        proxy(script));
  }

  private static SessionRuntimeIdentityV1 identity(
      FillStagedCommitMarketStateV1 marketState, GenerationId generation) {
    CoreSessionRuntimeCompositionIdentityV1.PortV1 port =
        new CoreSessionRuntimeCompositionIdentityV1.PortV1() {
          @Override
          public CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1 deriveRuntimeIdentity(
              String runtimeId,
              GenerationId generationId,
              Map<String, FillStagedCommitMarketStateV1> markets,
              FillImpactTransitionPolicyV1 impactPolicy,
              OrderReservationPolicyV1 reservationPolicy,
              MarketRuntimeConfigurationV1 configuration) {
            List<CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1> components =
                new ArrayList<CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1>();
            for (SessionRuntimeComponentV1 component : SessionRuntimeComponentV1.values()) {
              components.add(
                  new CoreSessionRuntimeCompositionIdentityV1.ComponentIdentityV1(
                      component, runtimeId + "/" + component.name()));
            }
            return new CoreSessionRuntimeCompositionIdentityV1.DerivedIdentityV1(
                components, COMPOSITION_HASH);
          }
        };
    String instrumentId = marketState.snapshot().instrumentId();
    return CoreSessionRuntimeCompositionIdentityV1.derive(
        port,
        "runtime-a",
        generation,
        Collections.singletonMap(instrumentId, marketState),
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(1_000_000L),
            RateBps.ofMinorUnits(20L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION),
        new OrderReservationPolicyV1(
            "cash-standard",
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(0L),
            Money.zero()),
        MarketRuntimeConfigurationV1.defaults(instrumentId));
  }

  private static Object proxy(TransportScript script) {
    return Proxy.newProxyInstance(adapterLoader, new Class<?>[] {transportClass}, script);
  }

  private static Object call(Object target, String name, Class<?>... types) {
    return call(target, name, types, new Object[0]);
  }

  private static Object call(Object target, String name, Class<?> type, Object argument) {
    return call(target, name, new Class<?>[] {type}, new Object[] {argument});
  }

  private static Object call(Object target, String name, Class<?>[] types, Object... arguments) {
    try {
      Method method = target.getClass().getMethod(name, types);
      return invoke(method, target, arguments);
    } catch (NoSuchMethodException failure) {
      throw new AssertionError(failure);
    }
  }

  private static Object callDeclared(Object target, String name) {
    try {
      Method method = target.getClass().getDeclaredMethod(name);
      method.setAccessible(true);
      return invoke(method, target);
    } catch (NoSuchMethodException failure) {
      throw new AssertionError(failure);
    }
  }

  private static Object invoke(Method method, Object target, Object... arguments) {
    try {
      return method.invoke(target, arguments);
    } catch (InvocationTargetException failure) {
      Throwable cause = failure.getCause();
      if (cause instanceof RuntimeException) {
        throw (RuntimeException) cause;
      }
      if (cause instanceof Error) {
        throw (Error) cause;
      }
      throw new AssertionError(cause);
    } catch (ReflectiveOperationException failure) {
      throw new AssertionError(failure);
    }
  }

  private static Class<?> load(String simpleName) throws ClassNotFoundException {
    return Class.forName(
        "org.sectorbourse.adapters.starsector.nativebridge." + simpleName, true, adapterLoader);
  }

  private static URLClassLoader openAdapterLoader(Path output) throws IOException {
    List<URL> urls = new ArrayList<URL>();
    urls.add(output.toUri().toURL());
    String apiJar = System.getenv("STARSECTOR_API_JAR");
    if (apiJar != null && Files.isRegularFile(Paths.get(apiJar))) {
      Path parent = Paths.get(apiJar).getParent();
      if (parent != null) {
        try (DirectoryStream<Path> jars = Files.newDirectoryStream(parent, "*.jar")) {
          for (Path jar : jars) {
            urls.add(jar.toUri().toURL());
          }
        }
      }
    }
    return new URLClassLoader(
        urls.toArray(new URL[urls.size()]), RustHostRuntimeCoreContractTest.class.getClassLoader());
  }

  private static final class TransportScript implements InvocationHandler {
    private final Fixture fixture;
    private int initializeCalls;
    private int legacyRestoreCalls;
    private int bootstrapCalls;
    private int hostSnapshotCalls;
    private int legacyHostViewCalls;
    private int snapshotCalls;
    private int exportCalls;
    private int restoreCommittedCalls;
    private int closeCalls;
    private long lastHostSnapshotHandleId = Long.MIN_VALUE;
    private long lastCloseHandleId = Long.MIN_VALUE;
    private long lastRestoreHandleId = Long.MIN_VALUE;
    private String lastHostSnapshotRequest;
    private String lastRestoreSnapshot;

    private TransportScript(Fixture fixture) {
      this.fixture = fixture;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      String name = method.getName();
      if ("toString".equals(name)) {
        return "HostRuntimeCoreFakeTransport";
      }
      if ("hashCode".equals(name)) {
        return Integer.valueOf(System.identityHashCode(proxy));
      }
      if ("equals".equals(name)) {
        return Boolean.valueOf(proxy == args[0]);
      }
      if ("initialize".equals(name)) {
        initializeCalls++;
        throw new UnsupportedOperationException("legacy initialize is retired");
      }
      if ("restore".equals(name)) {
        legacyRestoreCalls++;
        throw new UnsupportedOperationException("legacy restore is retired");
      }
      if ("bootstrapHostRuntime".equals(name)) {
        bootstrapCalls++;
        return fixture.bootstrapResponse;
      }
      if ("readHostRuntimeSnapshot".equals(name)) {
        hostSnapshotCalls++;
        lastHostSnapshotHandleId = ((Long) args[0]).longValue();
        lastHostSnapshotRequest = (String) args[1];
        return fixture.hostSnapshotResponse;
      }
      if ("readCommittedHostView".equals(name)) {
        legacyHostViewCalls++;
        throw new UnsupportedOperationException("ABI115 host view is not a production fallback");
      }
      if ("snapshot".equals(name)) {
        snapshotCalls++;
        return fixture.snapshotResponse;
      }
      if ("exportCommittedSnapshot".equals(name)) {
        exportCalls++;
        return fixture.exportResponse;
      }
      if ("restoreCommittedSnapshot".equals(name)) {
        restoreCommittedCalls++;
        lastRestoreHandleId = ((Long) args[0]).longValue();
        lastRestoreSnapshot = (String) args[1];
        return fixture.restoreResponse;
      }
      if ("close".equals(name)) {
        closeCalls++;
        lastCloseHandleId = ((Long) args[0]).longValue();
        return fixture.closeResponse;
      }
      throw new UnsupportedOperationException(name + " is not configured in fake transport");
    }
  }

  private static final class Fixture {
    private final long handleId;
    private final long sequence;
    private final String accountId = "acct-a";
    private final String instrumentId;
    private final FillStagedCommitMarketStateV1 marketState;
    private final String bootstrapResponse;
    private final String restoreResponse;
    private String hostSnapshotResponse;
    private final String snapshotResponse;
    private final String exportResponse;
    private final String closeResponse;

    private Fixture(long handleId, long sequence, String stateHash, String companyStatus) {
      this.handleId = handleId;
      this.sequence = sequence;
      CompanyIdentityV1 companyIdentity =
          new CompanyIdentityV1(
              CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
              "hegemony",
              "manufacturing",
              Optional.<String>empty(),
              0L,
              "sxb.company.test");
      this.instrumentId = EquityInstrumentIdentityV1.forCompany(companyIdentity);
      MarketBundle market = marketBundle(instrumentId, sequence, stateHash);
      this.marketState = market.state;

      CompanyMarketObservationV1 companyObservation =
          new CompanyMarketObservationV1(
              "market-a",
              "instance-a",
              repeat('7'),
              Optional.of("hegemony"),
              CompanyMarketOwnership.NPC,
              CompanyMarketVisibility.VISIBLE,
              "manufacturing",
              true,
              RatePpm.ofUnitInterval(1_000_000L),
              100L,
              200L,
              true,
              true,
              1L,
              false);
      CompanyLifecycleStateV1 companyState =
          new CompanyLifecycleStateV1(
              companyIdentity,
              MarketExistence.PRESENT,
              ObservationQuality.VALID,
              HistoryMaturity.MATURE,
              OwnershipReview.NONE,
              InstrumentLifecycle.ACTIVE,
              true,
              1L,
              1,
              1,
              0,
              0,
              1,
              0,
              1L,
              Optional.of(repeat('9')),
              CompanyLifecycleHashV1.fingerprintSetHash(
                  Collections.singletonList(companyObservation)),
              CompanyLifecycleHashV1.ownershipEvidenceHash(
                  Collections.singletonList(companyObservation)),
              RatePpm.ofUnitInterval(1_000_000L),
              100L,
              200L,
              Collections.singletonList("market-a"),
              Collections.singletonList(companyObservation),
              Collections.<String>emptySet(),
              Collections.<CompanyLifecycleBlockerV1>emptySet(),
              repeat('a'));
      CompanyLifecycleEventV1 lifecycleEvent =
          new CompanyLifecycleEventV1(
              "company-event-a",
              "company-event-key-a",
              companyIdentity.companyId(),
              Optional.<CompanyLifecycleStateV1>empty(),
              companyState,
              1L,
              repeat('b'),
              CompanyLifecycleReasonCodeV1.COMPANY_REGISTERED,
              repeat('a'));
      CompanyLifecycleSnapshotV1 lifecycle =
          new CompanyLifecycleSnapshotV1(
              Collections.singletonList(companyState),
              Collections.singletonList(lifecycleEvent),
              Collections
                  .<org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1>emptyList(),
              1L);
      String lifecycleJson = CompanyLifecycleSnapshotCodec.encode(lifecycle);
      IndustryDisruptionLedgerSnapshotV1 ledger =
          new IndustryDisruptionLedgerSnapshotV1(
              1L,
              Collections.singletonList(
                  IndustryDisruptionFacilityEvidenceV1.of(
                      "market-a:industry-a",
                      OptionalLong.of(30_000L),
                      OptionalLong.of(60_000L),
                      OptionalLong.empty(),
                      OptionalLong.empty(),
                      false,
                      true)));
      String ledgerJson = ledgerJson(ledger);
      String companyDayJson =
          "{\"schema_version\":1,\"canonical_encoding_version\":1,"
              + "\"lifecycle_snapshot\":\""
              + escape(lifecycleJson)
              + "\",\"shutdown_baseline\":"
              + ledgerJson
              + ",\"last_lifecycle_game_day\":null,\"last_capture_sequence\":null,"
              + "\"state_hash\":\""
              + COMPANY_DAY_HASH
              + "\"}";
      String hostSnapshotResult =
          "{\"schemaVersion\":1,\"revisionKey\":\""
              + stateHash
              + ":"
              + sequence
              + "\",\"campaignStartConfigurationJson\":null,\"market\":{\"stateHash\":\""
              + MARKET_HASH
              + "\",\"primaryInstrumentId\":\""
              + instrumentId
              + "\",\"lanes\":["
              + hostRuntimeLaneJson(instrumentId, market.state)
              + "]},\"previousCleanMarks\":{},\"recentCleanMarks\":{\""
              + instrumentId
              + "\":[100000]},\"account\":"
              + accountJson(stateHash)
              + ",\"orders\":{\"accountId\":\"acct-a\",\"instrumentId\":null,"
              + "\"orderId\":null,\"scope\":\"ALL\",\"orders\":[]},\"risk\":"
              + riskJson(instrumentId)
              + ",\"accountSummary\":{\"positionValueMinorUnits\":0,"
              + "\"availableToWithdrawMinorUnits\":0},\"companies\":"
              + companyProjectionJson(instrumentId, companyState, lifecycleEvent, ledger)
              + "}";
      this.hostSnapshotResponse =
          envelope(
              "HOST_RUNTIME_SNAPSHOT", handleId, sequence, stateHash, hostSnapshotResult, "null");
      this.snapshotResponse =
          envelope(
              "SNAPSHOT",
              handleId,
              sequence,
              stateHash,
              snapshotMetadata(
                  instrumentId, market.state, stateHash, lifecycleJson, companyDayJson, "{}"),
              quote(executionSnapshot(instrumentId, stateHash)));
      this.bootstrapResponse =
          envelope(
              "BOOTSTRAPPED",
              handleId,
              sequence,
              stateHash,
              "{\"bootstrapVersion\":1,\"primaryInstrumentId\":\""
                  + instrumentId
                  + "\",\"marketCount\":1,\"accountCount\":1,\"configurationHash\":\""
                  + RUNTIME_HASH
                  + "\",\"compositionHash\":\""
                  + COMPOSITION_HASH
                  + "\",\"bootstrapHash\":\""
                  + BOOTSTRAP_HASH
                  + "\"}",
              "null");
      this.restoreResponse =
          envelope(
              "RESTORED",
              handleId,
              sequence,
              stateHash,
              restoreMetadata(sequence, stateHash),
              "null");
      this.exportResponse =
          envelope(
              "COMMITTED_SNAPSHOT",
              handleId,
              sequence,
              stateHash,
              exportMetadata(sequence, stateHash),
              "null");
      this.closeResponse = envelope("CLOSED", handleId, sequence, stateHash, "null", "null");
    }

    static Fixture create(long handleId, long sequence, String stateHash, String companyStatus) {
      return new Fixture(handleId, sequence, stateHash, companyStatus);
    }
  }

  private static final class MarketBundle {
    private final FillStagedCommitMarketStateV1 state;

    private MarketBundle(FillStagedCommitMarketStateV1 state) {
      this.state = state;
    }
  }

  private static MarketBundle marketBundle(String instrumentId, long sequence, String stateHash) {
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            instrumentId,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION,
            1L);
    List<Quantity> cumulative = new ArrayList<Quantity>();
    List<Quantity> budgets = new ArrayList<Quantity>();
    List<Quantity> consumed = new ArrayList<Quantity>();
    for (int index = 1; index <= 10; index++) {
      cumulative.add(Quantity.ofUnits(index * 100L));
      budgets.add(Quantity.ofUnits(100L));
      consumed.add(Quantity.ofUnits(0L));
    }
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            instrumentId,
            1L,
            GENERATION,
            1L,
            repeat('9'),
            "open-input",
            repeat('e'),
            Quantity.ofUnits(1_000L),
            10,
            1L,
            repeat('9'),
            cumulative,
            budgets,
            repeat('9'),
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits(1_000L),
            Quantity.ofUnits(0L),
            consumed,
            6L,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            instrumentId,
            5L,
            1L,
            GENERATION,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_000L),
            Price.ofRaw(101_000L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(10_000L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(1_000L),
            Quantity.ofUnits(100L),
            Quantity.ofUnits(1_000L),
            Quantity.ofUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(10_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(10_000L),
            1L,
            impact.impactStateHash(),
            1L,
            repeat('9'),
            repeat('9'),
            "open-input",
            repeat('e'),
            "liquidity-input",
            repeat('f'),
            1L);
    return new MarketBundle(
        new FillStagedCommitMarketStateV1(
            snapshot,
            day,
            impact,
            InstrumentStatus.ACTIVE,
            InstrumentAvailability.TRADABLE,
            snapshot.cleanMark()));
  }

  private static String hostRuntimeLaneJson(
      String instrumentId, FillStagedCommitMarketStateV1 state) {
    return "{\"instrumentId\":\""
        + instrumentId
        + "\",\"instrumentStatus\":\""
        + state.instrumentStatus().name()
        + "\",\"availability\":\""
        + state.availability().name()
        + "\",\"executablePriceRaw\":"
        + state.executablePrice().raw()
        + ",\"snapshot\":"
        + hostRuntimeLiquiditySnapshotJson(state.snapshot())
        + ",\"dayState\":"
        + hostRuntimeDayStateJson(state.dayState())
        + ",\"impactState\":"
        + hostRuntimeImpactStateJson(state.impactState())
        + "}";
  }

  private static String hostRuntimeLiquiditySnapshotJson(LiquiditySnapshot snapshot) {
    return "{\"schemaVersion\":"
        + snapshot.schemaVersion()
        + ",\"canonicalEncodingVersion\":"
        + snapshot.canonicalEncodingVersion()
        + ",\"instrumentId\":\""
        + snapshot.instrumentId()
        + "\",\"tick\":"
        + snapshot.tick()
        + ",\"dayId\":"
        + snapshot.dayId()
        + ",\"generationId\":\""
        + snapshot.generationId()
        + "\",\"cleanMarkRaw\":"
        + snapshot.cleanMark().raw()
        + ",\"bidRaw\":"
        + snapshot.bid().raw()
        + ",\"askRaw\":"
        + snapshot.ask().raw()
        + ",\"spreadBps\":"
        + snapshot.spreadBps().minorUnits()
        + ",\"effectiveSpreadBps\":"
        + snapshot.effectiveSpreadBps().minorUnits()
        + ",\"lotSizeUnits\":"
        + snapshot.lotSizeUnits().units()
        + ",\"baseVolumeAtOpenUnits\":"
        + snapshot.baseVolumeAtOpen().units()
        + ",\"tickBudgetUnits\":"
        + snapshot.tickBudget().units()
        + ",\"dailyPlayerBudgetUnits\":"
        + snapshot.dailyPlayerBudget().units()
        + ",\"dailyPlayerConsumedUnits\":"
        + snapshot.dailyPlayerConsumed().units()
        + ",\"permanentImpact\":"
        + snapshot.permanentImpact().minorUnits()
        + ",\"temporaryImpactCapBps\":"
        + snapshot.temporaryImpactCapBps().minorUnits()
        + ",\"permanentImpactCapBps\":"
        + snapshot.permanentImpactCapBps().minorUnits()
        + ",\"inventoryPressureBps\":"
        + snapshot.inventoryPressureBps().minorUnits()
        + ",\"inventoryPressureCapBps\":"
        + snapshot.inventoryPressureCapBps().minorUnits()
        + ",\"impactStateVersion\":"
        + snapshot.impactStateVersion()
        + ",\"impactStateHash\":\""
        + snapshot.impactStateHash()
        + "\",\"liquidityPolicyVersion\":"
        + snapshot.liquidityPolicyVersion()
        + ",\"liquidityPolicyHash\":\""
        + snapshot.liquidityPolicyHash()
        + "\",\"marketBaseSnapshotHash\":\""
        + snapshot.marketBaseSnapshotHash()
        + "\",\"participantOpenInputId\":\""
        + snapshot.participantOpenInputId()
        + "\",\"participantOpenInputHash\":\""
        + snapshot.participantOpenInputHash()
        + "\",\"participantLiquidityInputId\":\""
        + snapshot.participantLiquidityInputId()
        + "\",\"participantLiquidityInputHash\":\""
        + snapshot.participantLiquidityInputHash()
        + "\",\"stateVersion\":"
        + snapshot.stateVersion()
        + "}";
  }

  private static String hostRuntimeDayStateJson(LiquidityDayState state) {
    return "{\"schemaVersion\":"
        + state.schemaVersion()
        + ",\"canonicalEncodingVersion\":"
        + state.canonicalEncodingVersion()
        + ",\"instrumentId\":\""
        + state.instrumentId()
        + "\",\"dayId\":"
        + state.dayId()
        + ",\"generationId\":\""
        + state.generationId()
        + "\",\"liquidityPolicyVersion\":"
        + state.liquidityPolicyVersion()
        + ",\"liquidityPolicyHash\":\""
        + state.liquidityPolicyHash()
        + "\",\"participantOpenInputId\":\""
        + state.participantOpenInputId()
        + "\",\"participantOpenInputHash\":\""
        + state.participantOpenInputHash()
        + "\",\"baseVolumeAtOpenUnits\":"
        + state.baseVolumeAtOpen().units()
        + ",\"ticksPerDay\":"
        + state.ticksPerDay()
        + ",\"tickAllocationPolicyVersion\":"
        + state.tickAllocationPolicyVersion()
        + ",\"tickAllocationPolicyHash\":\""
        + state.tickAllocationPolicyHash()
        + "\",\"tickCumulativeBudgetUnits\":"
        + quantityUnits(state.tickCumulativeBudget())
        + ",\"tickBudgetUnits\":"
        + quantityUnits(state.tickBudget())
        + ",\"tickAllocationCurveHash\":\""
        + state.tickAllocationCurveHash()
        + "\",\"effectivePlayerParticipationPpm\":"
        + state.effectivePlayerParticipationPpm().ppm()
        + ",\"dailyPlayerBudgetUnits\":"
        + state.dailyPlayerBudget().units()
        + ",\"dailyPlayerConsumedUnits\":"
        + state.dailyPlayerConsumed().units()
        + ",\"tickConsumedUnits\":"
        + quantityUnits(state.tickConsumed())
        + ",\"tickCursor\":"
        + state.tickCursor()
        + ",\"lastCommittedFillSeq\":"
        + state.lastCommittedFillSeq()
        + ",\"stateVersion\":"
        + state.stateVersion()
        + "}";
  }

  private static String hostRuntimeImpactStateJson(ImpactState state) {
    return "{\"schemaVersion\":"
        + state.schemaVersion()
        + ",\"canonicalEncodingVersion\":"
        + state.canonicalEncodingVersion()
        + ",\"instrumentId\":\""
        + state.instrumentId()
        + "\",\"permanentImpact\":"
        + state.permanentImpact().minorUnits()
        + ",\"permanentImpactCapBps\":"
        + state.permanentImpactCapBps().minorUnits()
        + ",\"inventoryPressureBps\":"
        + state.inventoryPressureBps().minorUnits()
        + ",\"inventoryPressureCapBps\":"
        + state.inventoryPressureCapBps().minorUnits()
        + ",\"lastPressureInputHash\":"
        + optionalStringJson(state.lastPressureInputHash())
        + ",\"lastPressureFillId\":"
        + optionalStringJson(state.lastPressureFillId())
        + ",\"lastDecayTick\":"
        + state.lastDecayTick()
        + ",\"lastFillSeq\":"
        + state.lastFillSeq()
        + ",\"mathAlgorithmVersion\":\""
        + state.mathAlgorithmVersion()
        + "\",\"stateVersion\":"
        + state.stateVersion()
        + "}";
  }

  private static String companyProjectionJson(
      String instrumentId,
      CompanyLifecycleStateV1 state,
      CompanyLifecycleEventV1 event,
      IndustryDisruptionLedgerSnapshotV1 ledger) {
    CompanyIdentityV1 identity = state.identity();
    List<String> covered = state.coveredMarketIds();
    List<String> missing = new ArrayList<String>(state.missingMarketIds());
    List<String> blockers = new ArrayList<String>();
    for (CompanyLifecycleBlockerV1 blocker : state.blockers()) {
      blockers.add(blocker.name());
    }
    return "{\"bound\":true,\"states\":[{\"instrumentId\":\""
        + instrumentId
        + "\",\"identity\":{\"companyId\":\""
        + identity.companyId()
        + "\",\"aggregationKind\":\""
        + identity.aggregationKind().name()
        + "\",\"factionId\":\""
        + identity.factionId()
        + "\",\"normalizedSector\":\""
        + identity.normalizedSector()
        + "\",\"independentMarketId\":"
        + optionalStringJson(identity.independentMarketId())
        + ",\"generation\":"
        + identity.generation()
        + ",\"displayNameKey\":\""
        + identity.displayNameKey()
        + "\",\"catalogOrigin\":null},\"marketExistence\":\""
        + state.marketExistence().name()
        + "\",\"observationQuality\":\""
        + state.observationQuality().name()
        + "\",\"historyMaturity\":\""
        + state.historyMaturity().name()
        + "\",\"ownershipReview\":\""
        + state.ownershipReview().name()
        + "\",\"instrumentLifecycle\":\""
        + state.instrumentLifecycle().name()
        + "\",\"listed\":"
        + state.listed()
        + ",\"lifecycleVersion\":"
        + state.lifecycleVersion()
        + ",\"validObservationWindows\":"
        + state.validObservationWindows()
        + ",\"consecutiveCompletePresentScans\":"
        + state.consecutiveCompletePresentScans()
        + ",\"consecutiveCompleteMissingScans\":"
        + state.consecutiveCompleteMissingScans()
        + ",\"consecutiveRebirthScans\":"
        + state.consecutiveRebirthScans()
        + ",\"consecutiveOwnershipStableScans\":"
        + state.consecutiveOwnershipStableScans()
        + ",\"consecutiveBelowDelistScans\":"
        + state.consecutiveBelowDelistScans()
        + ",\"lastValidObservationGameDay\":"
        + state.lastValidObservationGameDay()
        + ",\"lastSourceObservationHash\":"
        + optionalStringJson(state.lastSourceObservationHash())
        + ",\"marketFingerprintSetHash\":\""
        + state.marketFingerprintSetHash()
        + "\",\"ownershipEvidenceHash\":\""
        + state.ownershipEvidenceHash()
        + "\",\"coveragePpm\":"
        + state.coverage().ppm()
        + ",\"economicFlowProxy\":"
        + state.economicFlowProxy()
        + ",\"assetProxy\":"
        + state.assetProxy()
        + ",\"coveredMarketIds\":"
        + stringListJson(covered)
        + ",\"marketObservations\":["
        + marketObservationJson(state.marketObservations().get(0))
        + "],\"missingMarketIds\":"
        + stringListJson(missing)
        + ",\"blockers\":"
        + stringListJson(blockers)
        + ",\"policyHash\":\""
        + state.policyHash()
        + "\"}],\"newsEntries\":[{\"companyId\":\""
        + event.companyId()
        + "\",\"marketId\":null,\"gameDay\":"
        + event.gameDay()
        + ",\"tick\":0,\"kind\":\"LIFECYCLE_EVENT\",\"sourceId\":\""
        + event.eventId()
        + "\",\"sourceHash\":\""
        + event.eventHash()
        + "\",\"signalKind\":null,\"effectivePressureDeltaBps\":null,"
        + "\"lifecycleReason\":\""
        + event.reasonCode().name()
        + "\"}],\"industryDisruption\":"
        + industryLedgerProjectionJson(ledger)
        + "}";
  }

  private static String marketObservationJson(CompanyMarketObservationV1 observation) {
    return "{\"marketId\":\""
        + observation.marketId()
        + "\",\"marketInstanceId\":\""
        + observation.marketInstanceId()
        + "\",\"marketFingerprintHash\":\""
        + observation.marketFingerprintHash()
        + "\",\"ownerFactionId\":"
        + optionalStringJson(observation.ownerFactionId())
        + ",\"ownership\":\""
        + observation.ownership().name()
        + "\",\"visibility\":\""
        + observation.visibility().name()
        + "\",\"normalizedSector\":\""
        + observation.normalizedSector()
        + "\",\"sectorClassified\":"
        + observation.sectorClassified()
        + ",\"coveragePpm\":"
        + observation.coverage().ppm()
        + ",\"economicFlowProxy\":"
        + observation.economicFlowProxy()
        + ",\"assetProxy\":"
        + observation.assetProxy()
        + ",\"readable\":"
        + observation.readable()
        + ",\"activeEconomy\":"
        + observation.activeEconomy()
        + ",\"marketGeneration\":"
        + observation.marketGeneration()
        + ",\"replacementEvidence\":"
        + observation.replacementEvidence()
        + "}";
  }

  private static String industryLedgerProjectionJson(IndustryDisruptionLedgerSnapshotV1 ledger) {
    IndustryDisruptionFacilityEvidenceV1 facility = ledger.facilities().get(0);
    return "{\"lastGameDay\":"
        + ledger.lastGameDay()
        + ",\"facilities\":[{\"facilityId\":\""
        + facility.facilityId()
        + "\",\"monthlyIncomeMinorUnits\":"
        + optionalLongJson(facility.monthlyIncomeMinorUnits())
        + ",\"remainingDisruptedDaysMilli\":"
        + optionalLongJson(facility.remainingDisruptedDaysMilli())
        + ",\"permanentDamageMinorUnits\":"
        + optionalLongJson(facility.permanentDamageMinorUnits())
        + ",\"restartCostMinorUnits\":"
        + optionalLongJson(facility.restartCostMinorUnits())
        + ",\"functional\":"
        + facility.functional()
        + ",\"disrupted\":"
        + facility.disrupted()
        + "}]}";
  }

  private static String stringListJson(List<String> values) {
    StringBuilder output = new StringBuilder("[");
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        output.append(',');
      }
      output.append(quote(values.get(index)));
    }
    return output.append(']').toString();
  }

  private static String hostMarket(
      String instrumentId, FillStagedCommitMarketStateV1 state, long sequence, String stateHash) {
    LiquiditySnapshot s = state.snapshot();
    String quote =
        "{\"schemaVersion\":1,\"canonicalEncodingVersion\":1,\"instrumentId\":\""
            + instrumentId
            + "\",\"tick\":5,\"dayId\":1,\"generationId\":\""
            + GENERATION
            + "\",\"cleanMarkRaw\":"
            + s.cleanMark().raw()
            + ",\"bidRaw\":"
            + s.bid().raw()
            + ",\"askRaw\":"
            + s.ask().raw()
            + ",\"spreadBps\":"
            + s.spreadBps().minorUnits()
            + ",\"effectiveSpreadBps\":"
            + s.effectiveSpreadBps().minorUnits()
            + ",\"lotSizeUnits\":"
            + s.lotSizeUnits().units()
            + ",\"baseVolumeAtOpenUnits\":"
            + s.baseVolumeAtOpen().units()
            + ",\"tickBudgetUnits\":"
            + s.tickBudget().units()
            + ",\"dailyPlayerBudgetUnits\":"
            + s.dailyPlayerBudget().units()
            + ",\"dailyPlayerConsumedUnits\":"
            + s.dailyPlayerConsumed().units()
            + ",\"permanentImpact\":"
            + s.permanentImpact().minorUnits()
            + ",\"temporaryImpactCapBps\":"
            + s.temporaryImpactCapBps().minorUnits()
            + ",\"permanentImpactCapBps\":"
            + s.permanentImpactCapBps().minorUnits()
            + ",\"inventoryPressureBps\":"
            + s.inventoryPressureBps().minorUnits()
            + ",\"inventoryPressureCapBps\":"
            + s.inventoryPressureCapBps().minorUnits()
            + ",\"impactStateVersion\":"
            + s.impactStateVersion()
            + ",\"impactStateHash\":\""
            + s.impactStateHash()
            + "\",\"liquidityPolicyVersion\":"
            + s.liquidityPolicyVersion()
            + ",\"liquidityPolicyHash\":\""
            + s.liquidityPolicyHash()
            + "\",\"marketBaseSnapshotHash\":\""
            + s.marketBaseSnapshotHash()
            + "\",\"participantOpenInputId\":\""
            + s.participantOpenInputId()
            + "\",\"participantOpenInputHash\":\""
            + s.participantOpenInputHash()
            + "\",\"participantLiquidityInputId\":\""
            + s.participantLiquidityInputId()
            + "\",\"participantLiquidityInputHash\":\""
            + s.participantLiquidityInputHash()
            + "\",\"stateVersion\":"
            + s.stateVersion()
            + ",\"snapshotHash\":\""
            + s.snapshotHash()
            + "\"}";
    return "{\"primaryInstrumentId\":\""
        + instrumentId
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"quotes\":["
        + quote
        + "],\"tickConsumed\":{\""
        + instrumentId
        + "\":0},\"dayConsumed\":{\""
        + instrumentId
        + "\":0}}";
  }

  private static String executionSnapshot(String instrumentId, String stateHash) {
    return "{\"schema_version\":1,\"canonical_encoding_version\":1,"
        + "\"generation_id\":\""
        + GENERATION
        + "\",\"max_active_orders\":16,\"reservation_policy\":{\"policy_id\":\"cash-standard\","
        + "\"price_buffer_bps\":0,\"impact_buffer_bps\":0,\"fee_rate_bps\":0,"
        + "\"minimum_fee\":0,\"policy_hash\":\""
        + repeat('9')
        + "\"},\"account_ids\":[\"acct-a\"],\"ledger\":{},\"positions\":{},\"orders\":{},"
        + "\"state_hash\":\""
        + RUNTIME_HASH
        + "\"}";
  }

  private static String snapshotMetadata(
      String instrumentId,
      FillStagedCommitMarketStateV1 marketState,
      String stateHash,
      String lifecycleJson,
      String companyDayJson,
      String companyCatalogJson) {
    return "{\"runtimeStateHash\":\""
        + RUNTIME_HASH
        + "\",\"marketStateHash\":\""
        + MARKET_HASH
        + "\",\"marketStateJson\":\""
        + escape(marketStateJson(marketState))
        + "\",\"committedStateHash\":\""
        + stateHash
        + "\",\"primaryInstrumentId\":\""
        + instrumentId
        + "\",\"bootstrapHash\":\""
        + BOOTSTRAP_HASH
        + "\",\"productCatalogJson\":null,\"productQuoteJson\":null,"
        + "\"fundRuntimeJson\":null,\"dividendRuntimeJson\":null,"
        + "\"campaignStartConfigurationJson\":\""
        + escape(
            "{\"schemaVersion\":1,\"ticksPerDay\":1,\"boardLotSize\":1,"
                + "\"bootstrapSharesOutstandingUnits\":1000000,"
                + "\"bootstrapFallbackPriceRaw\":10000,\"multiInstrumentEnabled\":true,"
                + "\"maximumInstrumentCount\":4,\"companyProjectionPolicy\":{"
                + "\"policyVersion\":\"npc-equity-operating-company-v2\","
                + "\"eligibleRoles\":[\"PRODUCTIVE\"],\"eligibleKinds\":[\"INDUSTRY\"],"
                + "\"allowPlayerOwned\":true,\"allowNonFunctional\":false,"
                + "\"allowBuilding\":false,\"allowUpgrading\":false,"
                + "\"policyHash\":\""
                + repeat('1')
                + "\"},"
                + "\"valuationPolicyVersion\":\"valuation-v1\","
                + "\"minimumMarketCapCredits\":100,\"maximumMarketCapCredits\":1000000,"
                + "\"valuationPolicyHash\":\""
                + repeat('2')
                + "\","
                + "\"configurationHash\":\""
                + repeat('3')
                + "\"}")
        + "\","
        + "\"companyDayJson\":\""
        + escape(companyDayJson)
        + "\",\"companyLifecycleJson\":\""
        + escape(lifecycleJson)
        + "\",\"companyCatalogJson\":\""
        + escape(companyCatalogJson)
        + "\",\"terminationEventsJson\":null,\"terminationStoreJson\":null}";
  }

  private static String marketStateJson(FillStagedCommitMarketStateV1 state) {
    String snapshot = liquiditySnapshotJson(state.snapshot());
    String dayState = dayStateJson(state.dayState());
    String impactState = impactStateJson(state.impactState());
    String lane =
        "{\"instrumentStatus\":\""
            + state.instrumentStatus().name()
            + "\",\"availability\":\""
            + state.availability().name()
            + "\",\"executablePriceRaw\":"
            + state.executablePrice().raw()
            + ",\"snapshot\":"
            + snapshot
            + ",\"dayState\":"
            + dayState
            + ",\"impactState\":"
            + impactState
            + "}";
    String clock =
        "{\"codecVersion\":1,\"schemaVersion\":1,\"canonicalEncodingVersion\":1,"
            + "\"generationId\":\""
            + GENERATION
            + "\",\"dayId\":1,\"localTick\":5,\"ticksPerDay\":10,\"phase\":\"OPEN\","
            + "\"lanes\":["
            + lane
            + "],\"stateHash\":\""
            + CLOCK_HASH
            + "\"}";
    return "{\"codecVersion\":1,\"clockJson\":\""
        + escape(clock)
        + "\",\"impactPolicyJson\":\"{\\\"policyVersion\\\":1}\",\"ledgerTick\":7,"
        + "\"receipts\":[],\"officialCloseHistoryJson\":\"{\\\"schemaVersion\\\":1}\","
        + "\"stateHash\":\""
        + MARKET_HASH
        + "\"}";
  }

  private static String liquiditySnapshotJson(LiquiditySnapshot snapshot) {
    return "{\"schemaVersion\":"
        + snapshot.schemaVersion()
        + ",\"canonicalEncodingVersion\":"
        + snapshot.canonicalEncodingVersion()
        + ",\"instrumentId\":\""
        + snapshot.instrumentId()
        + "\",\"tick\":"
        + snapshot.tick()
        + ",\"dayId\":"
        + snapshot.dayId()
        + ",\"generationId\":\""
        + snapshot.generationId()
        + "\",\"cleanMarkRaw\":"
        + snapshot.cleanMark().raw()
        + ",\"bidRaw\":"
        + snapshot.bid().raw()
        + ",\"askRaw\":"
        + snapshot.ask().raw()
        + ",\"spreadBps\":"
        + snapshot.spreadBps().minorUnits()
        + ",\"effectiveSpreadBps\":"
        + snapshot.effectiveSpreadBps().minorUnits()
        + ",\"lotSizeUnits\":"
        + snapshot.lotSizeUnits().units()
        + ",\"baseVolumeAtOpenUnits\":"
        + snapshot.baseVolumeAtOpen().units()
        + ",\"tickBudgetUnits\":"
        + snapshot.tickBudget().units()
        + ",\"dailyPlayerBudgetUnits\":"
        + snapshot.dailyPlayerBudget().units()
        + ",\"dailyPlayerConsumedUnits\":"
        + snapshot.dailyPlayerConsumed().units()
        + ",\"permanentImpact\":"
        + snapshot.permanentImpact().minorUnits()
        + ",\"temporaryImpactCapBps\":"
        + snapshot.temporaryImpactCapBps().minorUnits()
        + ",\"permanentImpactCapBps\":"
        + snapshot.permanentImpactCapBps().minorUnits()
        + ",\"inventoryPressureBps\":"
        + snapshot.inventoryPressureBps().minorUnits()
        + ",\"inventoryPressureCapBps\":"
        + snapshot.inventoryPressureCapBps().minorUnits()
        + ",\"impactStateVersion\":"
        + snapshot.impactStateVersion()
        + ",\"impactStateHash\":\""
        + snapshot.impactStateHash()
        + "\",\"liquidityPolicyVersion\":"
        + snapshot.liquidityPolicyVersion()
        + ",\"liquidityPolicyHash\":\""
        + snapshot.liquidityPolicyHash()
        + "\",\"marketBaseSnapshotHash\":\""
        + snapshot.marketBaseSnapshotHash()
        + "\",\"participantOpenInputId\":\""
        + snapshot.participantOpenInputId()
        + "\",\"participantOpenInputHash\":\""
        + snapshot.participantOpenInputHash()
        + "\",\"participantLiquidityInputId\":\""
        + snapshot.participantLiquidityInputId()
        + "\",\"participantLiquidityInputHash\":\""
        + snapshot.participantLiquidityInputHash()
        + "\",\"stateVersion\":"
        + snapshot.stateVersion()
        + ",\"snapshotHash\":\""
        + snapshot.snapshotHash()
        + "\"}";
  }

  private static String dayStateJson(LiquidityDayState state) {
    return "{\"schemaVersion\":"
        + state.schemaVersion()
        + ",\"canonicalEncodingVersion\":"
        + state.canonicalEncodingVersion()
        + ",\"instrumentId\":\""
        + state.instrumentId()
        + "\",\"dayId\":"
        + state.dayId()
        + ",\"generationId\":\""
        + state.generationId()
        + "\",\"liquidityPolicyVersion\":"
        + state.liquidityPolicyVersion()
        + ",\"liquidityPolicyHash\":\""
        + state.liquidityPolicyHash()
        + "\",\"participantOpenInputId\":\""
        + state.participantOpenInputId()
        + "\",\"participantOpenInputHash\":\""
        + state.participantOpenInputHash()
        + "\",\"baseVolumeAtOpenUnits\":"
        + state.baseVolumeAtOpen().units()
        + ",\"ticksPerDay\":"
        + state.ticksPerDay()
        + ",\"tickAllocationPolicyVersion\":"
        + state.tickAllocationPolicyVersion()
        + ",\"tickAllocationPolicyHash\":\""
        + state.tickAllocationPolicyHash()
        + "\",\"tickCumulativeBudgetUnits\":"
        + quantityUnits(state.tickCumulativeBudget())
        + ",\"tickBudgetUnits\":"
        + quantityUnits(state.tickBudget())
        + ",\"tickAllocationCurveHash\":\""
        + state.tickAllocationCurveHash()
        + "\",\"effectivePlayerParticipationPpm\":"
        + state.effectivePlayerParticipationPpm().ppm()
        + ",\"dailyPlayerBudgetUnits\":"
        + state.dailyPlayerBudget().units()
        + ",\"dailyPlayerConsumedUnits\":"
        + state.dailyPlayerConsumed().units()
        + ",\"tickConsumedUnits\":"
        + quantityUnits(state.tickConsumed())
        + ",\"tickCursor\":"
        + state.tickCursor()
        + ",\"lastCommittedFillSeq\":"
        + state.lastCommittedFillSeq()
        + ",\"stateVersion\":"
        + state.stateVersion()
        + ",\"liquidityDayStateHash\":\""
        + state.liquidityDayStateHash()
        + "\"}";
  }

  private static String impactStateJson(ImpactState state) {
    return "{\"schemaVersion\":"
        + state.schemaVersion()
        + ",\"canonicalEncodingVersion\":"
        + state.canonicalEncodingVersion()
        + ",\"instrumentId\":\""
        + state.instrumentId()
        + "\",\"permanentImpact\":"
        + state.permanentImpact().minorUnits()
        + ",\"permanentImpactCapBps\":"
        + state.permanentImpactCapBps().minorUnits()
        + ",\"inventoryPressureBps\":"
        + state.inventoryPressureBps().minorUnits()
        + ",\"inventoryPressureCapBps\":"
        + state.inventoryPressureCapBps().minorUnits()
        + ",\"lastPressureInputHash\":"
        + optionalStringJson(state.lastPressureInputHash())
        + ",\"lastPressureFillId\":"
        + optionalStringJson(state.lastPressureFillId())
        + ",\"lastDecayTick\":"
        + state.lastDecayTick()
        + ",\"lastFillSeq\":"
        + state.lastFillSeq()
        + ",\"mathAlgorithmVersion\":\""
        + state.mathAlgorithmVersion()
        + "\",\"stateVersion\":"
        + state.stateVersion()
        + ",\"impactStateHash\":\""
        + state.impactStateHash()
        + "\"}";
  }

  private static String quantityUnits(List<Quantity> values) {
    StringBuilder result = new StringBuilder("[");
    for (int index = 0; index < values.size(); index++) {
      if (index > 0) {
        result.append(',');
      }
      result.append(values.get(index).units());
    }
    return result.append(']').toString();
  }

  private static String optionalStringJson(Optional<String> value) {
    return value.isPresent() ? "\"" + escape(value.get()) + "\"" : "null";
  }

  private static String accountJson(String stateHash) {
    return "{\"accountId\":\"acct-a\",\"cash\":{\"freeMinorUnits\":0,"
        + "\"reservedOrderMinorUnits\":0,\"restrictedShortMinorUnits\":0,"
        + "\"settlementHoldbackMinorUnits\":0,\"payableReserveMinorUnits\":0,"
        + "\"totalMinorUnits\":0,\"ledgerVersion\":0,\"ledgerHash\":\""
        + stateHash
        + "\"},\"positions\":[],\"openReservations\":[],\"recentFills\":[],"
        + "\"recentLedgerEvents\":[],\"realizedPnl\":{\"available\":false,"
        + "\"valueMinorUnits\":null,\"source\":\"TEST\","
        + "\"unavailableReason\":\"UNAVAILABLE\"},\"unrealizedPnlSummary\":"
        + "{\"positions\":[],\"totalUnrealizedPnlMinorUnits\":null,"
        + "\"totalCostBasisMinorUnits\":null,\"direction\":\"UNAVAILABLE\","
        + "\"complete\":false,\"returnPercentText\":\"-\"},"
        + "\"lifecycleTerminalStatuses\":[],\"evidence\":{"
        + "\"source\":\"COMMITTED_LIVE_RUNTIME_STATE_HASH\",\"snapshotStateHash\":\""
        + stateHash
        + "\"}}";
  }

  private static String riskJson(String instrumentId) {
    StockRiskPolicyV1 policy = StockRiskPolicyV1.currentRetailDefault();
    String circuitBreaker =
        "{\"instrumentId\":\""
            + instrumentId
            + "\",\"evaluationDay\":1,\"evaluationTick\":5,"
            + "\"stateSchemaVersion\":1,\"policyId\":\"circuit-breaker-retail-v1\","
            + "\"policySchemaVersion\":1,\"abnormalTickMoveBpsRaw\":300,"
            + "\"volatilityMultiple\":3,\"volatilityLookbackTicks\":20,\"pauseTicks\":2,"
            + "\"dailyLimitMoveBpsRaw\":500,\"multiDayLimitMoveBpsRaw\":1000,"
            + "\"cooldownDays\":2,\"lastTick\":null,\"lastDay\":null,"
            + "\"lastAcceptedTick\":null,\"lastAcceptedRiskPriceRaw\":null,"
            + "\"lastAcceptedBidRaw\":null,\"lastAcceptedAskRaw\":null,"
            + "\"lastObservedPriceRaw\":null,\"currentDayReferencePriceRaw\":null,"
            + "\"recentMoveSampleCount\":0,\"recentNormalVolatilityBpsRaw\":0,"
            + "\"latestRecentMoveBpsRaw\":null,\"pausedUntilTick\":null,"
            + "\"dailyLimitDay\":null,\"cooldownUntilDay\":null,"
            + "\"currentlyPaused\":false,\"currentlyDailyLimited\":false,"
            + "\"currentlyInCooldown\":false,\"currentMode\":\"NORMAL\"}";
    return "{\"available\":false,\"view\":{\"evaluationStatus\":\"UNAVAILABLE\","
        + "\"riskStatus\":null,\"reasonCode\":\"MISSING_MARK\",\"riskPolicyId\":\""
        + policy.policyId()
        + "\",\"riskPolicyHash\":\""
        + policy.policyHash()
        + "\",\"snapshot\":null,\"riskAccountProjection\":{"
        + "\"riskPositionOrder\":[],\"borrow\":{\"pools\":[],\"contracts\":[],"
        + "\"recalledContractCount\":0,\"buyInRequiredContractCount\":0,"
        + "\"borrowDataUnavailable\":false},\"activeRiskOrderCount\":0},\"circuitBreakers\":["
        + circuitBreaker
        + "]}}";
  }

  private static String side(
      String status, String stateHash, String snapshotJson, long itemCount, String reasonCode) {
    return "{\"status\":\""
        + status
        + "\",\"stateHash\":\""
        + stateHash
        + "\",\"snapshotJson\":\""
        + escape(snapshotJson)
        + "\",\"itemCount\":"
        + itemCount
        + ",\"reasonCode\":"
        + reasonCode
        + "}";
  }

  private static String unbound() {
    return "{\"status\":\"UNBOUND\",\"stateHash\":null,\"snapshotJson\":null,"
        + "\"itemCount\":null,\"reasonCode\":\"OPTIONAL_SIDE_DOMAIN_NOT_BOUND\"}";
  }

  private static String restoreMetadata(long sequence, String stateHash) {
    return "{\"snapshotKey\":\""
        + SNAPSHOT_KEY
        + "\",\"buildId\":\""
        + BUILD_ID
        + "\",\"stateSchemaVersion\":1,\"envelopeSchemaVersion\":1,"
        + "\"committedStateHash\":\""
        + stateHash
        + "\",\"sequence\":"
        + sequence
        + ",\"stateLen\":"
        + STATE_LEN
        + ",\"compressedLen\":"
        + COMPRESSED_LEN
        + ",\"envelopeLen\":"
        + ENVELOPE_LEN
        + ",\"stateSha256\":\""
        + STATE_SHA
        + "\",\"compressedSha256\":\""
        + COMPRESSED_SHA
        + "\"}";
  }

  private static String exportMetadata(long sequence, String stateHash) {
    return "{\"singleKeySnapshot\":\""
        + escape(SNAPSHOT_TEXT)
        + "\","
        + restoreMetadata(sequence, stateHash).substring(1);
  }

  private static String envelope(
      String status,
      long handleId,
      long sequence,
      String stateHash,
      String result,
      String snapshotJson) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":"
        + handleId
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + result
        + ",\"snapshotJson\":"
        + snapshotJson
        + "}";
  }

  private static String ledgerJson(IndustryDisruptionLedgerSnapshotV1 ledger) {
    IndustryDisruptionFacilityEvidenceV1 facility = ledger.facilities().get(0);
    return "{\"last_game_day\":"
        + ledger.lastGameDay()
        + ",\"observation_hash\":\""
        + ledger.observationHash()
        + "\",\"facilities\":[{\"facility_id\":\""
        + facility.facilityId()
        + "\",\"monthly_income_minor_units\":"
        + optionalLongJson(facility.monthlyIncomeMinorUnits())
        + ",\"remaining_disrupted_days_milli\":"
        + optionalLongJson(facility.remainingDisruptedDaysMilli())
        + ",\"permanent_damage_minor_units\":"
        + optionalLongJson(facility.permanentDamageMinorUnits())
        + ",\"restart_cost_minor_units\":"
        + optionalLongJson(facility.restartCostMinorUnits())
        + ",\"functional\":"
        + facility.functional()
        + ",\"disrupted\":"
        + facility.disrupted()
        + "}],\"state_hash\":\""
        + ledger.stateHash()
        + "\"}";
  }

  private static String optionalLongJson(OptionalLong value) {
    return value.isPresent() ? Long.toString(value.getAsLong()) : "null";
  }

  private static String quote(String source) {
    return "\"" + escape(source) + "\"";
  }

  private static String escape(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static String repeat(char value) {
    char[] chars = new char[64];
    Arrays.fill(chars, value);
    return new String(chars);
  }
}
