/*
 * 测试职责：验证 ABI137 服务的规范请求、Rust 冻结响应重建、错误映射、畸形响应与失败关闭。
 * 边界：只使用冻结响应资源和内存 DTO，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.modules.participant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.contracts.market.MarketSchemaVersions;
import org.sectorbourse.contracts.market.MarketSnapshotHashes;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.participant.ParticipantMarketContextV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalBatchV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.testfixtures.ParticipantTestContextFactoryV1;

class ParticipantMarketBootstrapServiceV1Test {
  private static final String INITIAL_RESPONSE =
      withContextPayload(
          resource(
              "/org/sectorbourse/modules/participant/participant-market-bootstrap-initial-v137.json"));
  private static final String ACTIVE_RESPONSE =
      withContextPayload(
          resource(
              "/org/sectorbourse/modules/participant/participant-market-bootstrap-active-v137.json"));
  private static final String NEXT_RESPONSE =
      withContextPayload(
          resource(
              "/org/sectorbourse/modules/participant/participant-market-bootstrap-next-v137.json"));
  private static final String CONFLICT_RESPONSE =
      withContextPayload(
          resource(
              "/org/sectorbourse/modules/participant/participant-market-bootstrap-conflict-v137.json"));
  private static final String INSTRUMENT_SPEC_HASH = repeat('a');
  private static final String MARKET_OPEN_BASE_HASH = repeat('b');

  @Test
  void serializesInitialCanonicalRequestAndReconstructsFrozenProjection() {
    AtomicReference<String> captured = new AtomicReference<String>();
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              captured.set(request);
              return INITIAL_RESPONSE;
            });

    ParticipantMarketBootstrapServiceV1.ResultV1 result =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            INSTRUMENT_SPEC_HASH,
            MARKET_OPEN_BASE_HASH,
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            Optional.<PublicMarketSignalBatchV1>empty(),
            Optional.<ParticipantMarketContextV1>empty());

    assertEquals(
        "{\"generationId\":\"0000000001\",\"instrumentId\":\"equity:a\",\"dayId\":10,"
            + "\"seed\":42,\"sharesOutstandingUnits\":10000000,\"syntheticActivityUnits\":1000000,"
            + "\"instrumentSpecHash\":\""
            + INSTRUMENT_SPEC_HASH
            + "\",\"marketOpenBaseHash\":\""
            + MARKET_OPEN_BASE_HASH
            + "\",\"previousDaySummaryHash\":null,\"previousLiquiditySnapshotHash\":\""
            + MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH
            + "\",\"signalBatch\":null,\"previousContextPayload\":null}",
        captured.get());
    assertEquals(1L, result.state().stateVersion());
    assertEquals(1L, result.openInput().instrumentStateVersion());
    assertEquals(
        "b8547b83906da64025e16550df22a1b4cb6e1916e3fc9f79cc960d37b084b2ec",
        result.state().stateHash());
    assertEquals(
        "c180c7e2b28778592af4d93e9f1722ca89ae91125fc502684c46ad016adf38aa",
        result.openInput().inputHash());
    assertEquals(-184L, result.projection().observation().flowPressureBps().minorUnits());
    assertFalse(result.eventInput().isPresent());
    assertTrue(result.context().sourceSignals().isEmpty());
    assertEquals(
        "76493ca33ab2074a9768fb77f391737202bdfe3252e90b972d6820f9b414f809",
        result.context().contextHash());
  }

  @Test
  void activeSignalVectorUsesRustSelectionInterpretationAndClosedHashes() {
    PublicMarketSignalBatchV1 batch = batch("event-a", -1_000_000L);
    AtomicReference<String> captured = new AtomicReference<String>();
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              captured.set(request);
              return ACTIVE_RESPONSE;
            });

    ParticipantMarketBootstrapServiceV1.ResultV1 result =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            INSTRUMENT_SPEC_HASH,
            MARKET_OPEN_BASE_HASH,
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            Optional.of(batch),
            Optional.<ParticipantMarketContextV1>empty());

    String request = captured.get();
    assertTrue(request.contains("\"batchHash\":\"" + batch.batchHash() + "\""));
    assertTrue(request.contains("\"sourceHash\":\"" + batch.signals().get(0).sourceHash() + "\""));
    assertTrue(request.contains("\"sourceWeightPpm\":800000"));
    assertTrue(request.contains("\"capacityLossPpm\":null"));
    assertFalse(request.contains("\"confidencePpm\""));
    assertTrue(result.eventInput().isPresent());
    assertEquals(-800_000L, result.eventInput().get().pressureDeltaBps().minorUnits());
    assertEquals(24_000L, result.eventInput().get().attentionDeltaPpm().ppm());
    assertEquals(-100_000L, result.projection().observation().flowPressureBps().minorUnits());
    assertEquals(1, result.context().sourceSignals().size());
    assertEquals(
        "b9872f8a92a2b3948456c6b81408389590bfed63e1ee6b0c1ae194227c261b2b",
        result.context().contextHash());
  }

  @Test
  void previousContextRoundTripReconstructsNextDayFrozenProjection() {
    AtomicReference<String> response = new AtomicReference<String>(INITIAL_RESPONSE);
    AtomicReference<String> captured = new AtomicReference<String>();
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              captured.set(request);
              return response.get();
            });
    ParticipantMarketBootstrapServiceV1.ResultV1 first =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            INSTRUMENT_SPEC_HASH,
            MARKET_OPEN_BASE_HASH,
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            Optional.<PublicMarketSignalBatchV1>empty(),
            Optional.<ParticipantMarketContextV1>empty());

    response.set(NEXT_RESPONSE);
    ParticipantMarketBootstrapServiceV1.ResultV1 second =
        service.create(
            "0000000001",
            "equity:a",
            11L,
            42L,
            10_000_000L,
            1_000_000L,
            INSTRUMENT_SPEC_HASH,
            MARKET_OPEN_BASE_HASH,
            Optional.of(first.context().contextHash()),
            first.liquidityInput().inputHash(),
            Optional.<PublicMarketSignalBatchV1>empty(),
            Optional.of(first.context()));

    assertEquals(2L, second.state().stateVersion());
    assertEquals(2L, second.openInput().instrumentStateVersion());
    assertEquals(first.context().contextHash(), second.openInput().previousDaySummaryHash().get());
    assertEquals(
        "002fae5a6db26b46e21fc4d2f9567084ea20e883b8b04e68b36084f055e69e00",
        second.context().contextHash());
    assertTrue(
        captured.get().contains("\"previousDaySummaryHash\":\"" + first.context().contextHash()));
    assertTrue(captured.get().contains("\"previousContextPayload\":\"SXB-PMC-1:"));
    assertFalse(captured.get().contains("\"openDayId\":10"));
  }

  @Test
  void conflictSignalVectorReconstructsNonzeroConflictStateAndAppliedSource() {
    PublicMarketSignalV1 damage =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            "event-a",
            10L,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(30_000L),
            RateBps.ofMinorUnits(-1_000_000L),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(50_000L),
            RatePpm.ofUnitInterval(800_000L),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.<RatePpm>empty(),
            Optional.of(RateBps.ofMinorUnits(15_000_000L)),
            Optional.of(RatePpm.ofUnitInterval(800_000L)),
            3);
    PublicMarketSignalBatchV1 batch =
        new PublicMarketSignalBatchV1("equity:a", Collections.singletonList(damage));
    AtomicReference<String> captured = new AtomicReference<String>();
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              captured.set(request);
              return CONFLICT_RESPONSE;
            });

    ParticipantMarketBootstrapServiceV1.ResultV1 result =
        service.create(
            "0000000001",
            "equity:a",
            10L,
            42L,
            10_000_000L,
            1_000_000L,
            INSTRUMENT_SPEC_HASH,
            MARKET_OPEN_BASE_HASH,
            Optional.<String>empty(),
            MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
            Optional.of(batch),
            Optional.<ParticipantMarketContextV1>empty());

    assertEquals(800_000L, result.context().conflictState().warIntensityPpm().ppm());
    assertEquals(12_001_970L, result.context().conflictState().expectedWarRiskBps().minorUnits());
    assertEquals(1, result.context().conflictState().appliedDamageSourceHashes().size());
    assertEquals(
        "78d111b713c0a8fb450c69650b96a3e4937de0fbb62701173ec153a6c1ec4e62",
        result.context().conflictState().appliedDamageSourceHashes().get(0));
    assertEquals(
        "e70767e0c571547955f7433e5681ea06c7483a2ecc2f8fb2317fbf56a098d5c5",
        result.context().contextHash());
    assertTrue(
        captured
            .get()
            .contains(
                "\"sourceHash\":\"ca7f5b42bcb4ca68dd3f360f108921cb7a22b8d2868d11eee37db228d7703333\""));
    assertTrue(
        captured
            .get()
            .contains(
                "\"batchHash\":\"f20c9730bb300cb85cce0e1780bea23963fb3c5b0ec6d52c06e6fde904610cf5\""));
  }

  @Test
  void serializesPreviousContextSubsetAndFailsClosedOnNativeException() {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            "event-a",
            10L,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(30_000L),
            RateBps.ofMinorUnits(-1_000_000L),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(50_000L),
            RatePpm.ofUnitInterval(800_000L),
            3);
    ParticipantMarketContextV1 previous =
        ParticipantTestContextFactoryV1.context("equity:a", 10L, Collections.singletonList(signal));
    AtomicReference<String> captured = new AtomicReference<String>();
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              captured.set(request);
              throw new IllegalStateException("transport stop");
            });

    assertThrows(
        IllegalStateException.class,
        () ->
            service.create(
                "0000000001",
                "equity:a",
                11L,
                42L,
                10_000_000L,
                1_000_000L,
                INSTRUMENT_SPEC_HASH,
                MARKET_OPEN_BASE_HASH,
                Optional.of(previous.contextHash()),
                repeat('c'),
                Optional.<PublicMarketSignalBatchV1>empty(),
                Optional.of(previous)));
    assertTrue(captured.get().contains("\"previousContextPayload\":\"SXB-PMC-1:"));
    assertFalse(captured.get().contains("\"previousContext\":{"));
    assertFalse(captured.get().contains("\"openInstrumentId\":\"equity:a\""));
  }

  @Test
  void mapsStableDiagnosticsToOriginalExceptionCategories() {
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-QUANTITIES", IllegalArgumentException.class);
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-SELECTION", IllegalStateException.class);
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-OPEN-INPUT", IllegalStateException.class);
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-LIQUIDITY-INPUT", IllegalStateException.class);
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-CONTEXT", IllegalStateException.class);
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-REQUEST", IllegalStateException.class);
    assertFailure("SXB-PARTICIPANT-BOOTSTRAP-SERIALIZE", IllegalStateException.class);
    assertFailure("SXB-PARTICIPANT-DAY-OVERFLOW", ArithmeticException.class);
    assertFailure("SXB-PARTICIPANT-FLOW-OVERFLOW", ArithmeticException.class);
    assertFailure("SXB-CONFLICT-OVERFLOW", ArithmeticException.class);
    assertFailure("SXB-PUBLIC-SIGNAL-OVERFLOW", IllegalArgumentException.class);
    assertFailure("SXB-PARTICIPANT-SIGNAL-SELECT-INPUT", IllegalArgumentException.class);
    assertFailure("SXB-CONFLICT-CAPACITY", IllegalStateException.class);
    assertFailure("SXB-UNKNOWN-DIAGNOSTIC", IllegalStateException.class);
  }

  @Test
  void rejectsMalformedOrSemanticallyInconsistentResponses() {
    String tamperedStateHash =
        ACTIVE_RESPONSE.replace(
            "9173e27f57f7717313afa8c3edb9c18a8a929bea20d30907488b51156f7ae444", repeat('0'));
    String tamperedOpenHash =
        ACTIVE_RESPONSE.replace(
            "34a936c5688db869caf85d571a6ca09bf0d27ab67bbe060af1c51e82aaebbff1", repeat('1'));
    String malformedContextHash =
        ACTIVE_RESPONSE.replace(
            "b9872f8a92a2b3948456c6b81408389590bfed63e1ee6b0c1ae194227c261b2b",
            "z" + repeat('2').substring(1));
    String malformedContextPayload =
        ACTIVE_RESPONSE.replace(
            "\"contextPayload\":\"SXB-PMC-1:", "\"contextPayload\":\"SXB-PMC-2:");
    String missingField = ACTIVE_RESPONSE.replace("\"diagnosticCode\":null,", "");
    String extraField = ACTIVE_RESPONSE.replaceFirst("\\{", "{\"extra\":1,");
    String duplicateField = ACTIVE_RESPONSE.replaceFirst("\\{", "{\"schemaVersion\":1,");
    String wrongKind = ACTIVE_RESPONSE.replace("PARTICIPANT_MARKET_BOOTSTRAP", "OTHER");
    String eventHashMissing =
        ACTIVE_RESPONSE.replace(
            "\"eventInputHash\":\"c32535d4a96dd91c43021cdfa1931c507b8c39de944d74eac94535786e93aa08\"",
            "\"eventInputHash\":null");
    List<String> malformed =
        Arrays.asList(
            null,
            "{}",
            "{",
            missingField,
            extraField,
            duplicateField,
            wrongKind,
            tamperedStateHash,
            tamperedOpenHash,
            malformedContextHash,
            malformedContextPayload,
            eventHashMissing,
            ACTIVE_RESPONSE.replace("\"status\":\"PROJECTED\"", "\"status\":\"UNKNOWN\""));
    for (String response : malformed) {
      ParticipantMarketBootstrapServiceV1 service =
          new ParticipantMarketBootstrapServiceV1(request -> response);
      assertThrows(
          IllegalStateException.class,
          () ->
              service.create(
                  "0000000001",
                  "equity:a",
                  10L,
                  42L,
                  10_000_000L,
                  1_000_000L,
                  INSTRUMENT_SPEC_HASH,
                  MARKET_OPEN_BASE_HASH,
                  Optional.<String>empty(),
                  MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                  Optional.of(batch("event-a", -1_000_000L)),
                  Optional.<ParticipantMarketContextV1>empty()),
          String.valueOf(response));
    }
  }

  @Test
  void nativeFailureAndUnboundTransportFailClosed() {
    ParticipantMarketBootstrapServiceV1 linkageFailure =
        new ParticipantMarketBootstrapServiceV1(
            request -> {
              throw new LinkageError("native unavailable");
            });
    assertThrows(
        IllegalStateException.class,
        () ->
            linkageFailure.create(
                "0000000001",
                "equity:a",
                10L,
                42L,
                10_000_000L,
                1_000_000L,
                INSTRUMENT_SPEC_HASH,
                MARKET_OPEN_BASE_HASH,
                Optional.<String>empty(),
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                Optional.<PublicMarketSignalBatchV1>empty(),
                Optional.<ParticipantMarketContextV1>empty()));
    assertThrows(NullPointerException.class, () -> new ParticipantMarketBootstrapServiceV1(null));
    assertThrows(
        NullPointerException.class, () -> ParticipantMarketBootstrapTransportV1.bind(null));
  }

  @Test
  void parsesCommittedNativeContextSnapshotShape() {
    ParticipantMarketContextV1 context =
        ParticipantMarketBootstrapProtocolV1.parseNativeContextObject(
            StrictJson.parseObject(
                resource(
                    "/org/sectorbourse/modules/participant/participant-market-context-native-v1.json")));
    assertEquals(
        "e9b83fe35e6fa386dcfb7bd454bd78fc872c721fb6ebc830c8a4dd410864a922", context.contextHash());
    assertEquals("SXB-PMC-1:AA==", context.canonicalPayload());
    assertEquals("participant-open-day2-0", context.openInput().inputId());
    assertEquals(
        "4437f61fecc4f9b98b4746bf4329a3af186dd5c897adacf139dad596ab28a835",
        context.flowState().stateHash());
    assertEquals(
        "004d8e075ac1304c2aae5c32144acf2dbc32917a178dede5e6a1db45c178cd8d",
        context.flowPolicy().policyHash());
    assertEquals(
        "6e7388aad7050007c3c13ab756b527aa71dd4980682b0b814e12b7bd9b76cfd4",
        context.conflictState().stateHash());
    assertTrue(context.sourceSignals().isEmpty());
  }

  private static void assertFailure(
      String diagnosticCode, Class<? extends RuntimeException> expected) {
    ParticipantMarketBootstrapServiceV1 service =
        new ParticipantMarketBootstrapServiceV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"diagnosticCode\":\""
                    + diagnosticCode
                    + "\",\"result\":null}");
    assertThrows(
        expected,
        () ->
            service.create(
                "0000000001",
                "equity:a",
                10L,
                42L,
                10_000_000L,
                1_000_000L,
                INSTRUMENT_SPEC_HASH,
                MARKET_OPEN_BASE_HASH,
                Optional.<String>empty(),
                MarketSnapshotHashes.GENESIS_SNAPSHOT_HASH,
                Optional.<PublicMarketSignalBatchV1>empty(),
                Optional.<ParticipantMarketContextV1>empty()));
  }

  private static PublicMarketSignalBatchV1 batch(String sourceId, long pressureBps) {
    PublicMarketSignalV1 signal =
        PublicMarketSignalV1.create(
            MarketSchemaVersions.SCHEMA_VERSION,
            MarketSchemaVersions.CANONICAL_ENCODING_VERSION,
            PublicMarketSignalKindV1.COMMODITY_DEFICIT,
            sourceId,
            10L,
            "market-a",
            "faction-a",
            Optional.of("commodity-a"),
            RatePpm.ofPpm(30_000L),
            RateBps.ofMinorUnits(pressureBps),
            RatePpm.ofUnitInterval(250_000L),
            RatePpm.ofUnitInterval(50_000L),
            RatePpm.ofUnitInterval(800_000L),
            3);
    return new PublicMarketSignalBatchV1("equity:a", Collections.singletonList(signal));
  }

  private static String resource(String path) {
    try (InputStream input =
        ParticipantMarketBootstrapServiceV1Test.class.getResourceAsStream(path)) {
      if (input == null) {
        throw new IllegalStateException("missing test resource: " + path);
      }
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int read;
      while ((read = input.read(buffer)) >= 0) {
        output.write(buffer, 0, read);
      }
      return new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
    } catch (IOException failure) {
      throw new IllegalStateException("could not read test resource: " + path, failure);
    }
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }

  private static String withContextPayload(String response) {
    int end = response.lastIndexOf("}}");
    if (end < 0) {
      throw new IllegalStateException("bootstrap response fixture is malformed");
    }
    return response.substring(0, end) + ",\"contextPayload\":\"SXB-PMC-1:AA==\"}}";
  }
}
