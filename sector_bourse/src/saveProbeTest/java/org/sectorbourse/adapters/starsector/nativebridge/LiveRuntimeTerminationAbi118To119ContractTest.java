/*
 * 测试职责：验证 ABI118/119 终止写命令与只读状态查询的 Java 强类型客户端闭环。
 * 边界：只使用注入式 Transport 与仓库冻结 JSON 向量，不加载 DLL、不接触游戏或存档。
 * ABI 形状：SETTLE 回执、store 快照与 execution 查询均携带 Rust typed camelCase ledgerTransaction(s)，金额为 minor units、数量为 units。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationCommandResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationCommandStatusV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationEvaluatePriceResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationIssuePlanResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationRecordEventResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationRegisterQuoteResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationSettleCommandResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.TerminationStateResultV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1.Transport;

class LiveRuntimeTerminationAbi118To119ContractTest {
  private static final String GENERATION = "0000000001";
  private static final String CURRENT_HASH = repeat('a');
  private static final String NEXT_HASH = repeat('1');
  private static final String STORE_HASH = repeat('9');
  private static final String EVENTS_HASH = repeat('8');
  private static final String COMPANY_DAY_HASH = repeat('7');
  private static final FixtureV1 FIXTURES = FixtureV1.load();

  @Test
  void allFiveWriteActionsParseAppliedResults() {
    TransportScript recordTransport = new TransportScript();
    recordTransport.terminationResponse =
        commandResponse("APPLIED", 1L, NEXT_HASH, recordEventResult("CREATED"));
    LiveRuntimeClientV1 recordClient = newClient(recordTransport);
    TerminationCommandResultV1 record = recordClient.terminationCommand(recordEventRequest(0L));
    assertEquals(TerminationCommandStatusV1.APPLIED, record.status());
    assertEquals(LiveRuntimeClientV1.TerminationActionV1.RECORD_EVENT, record.action());
    TerminationRecordEventResultV1 recordPayload =
        assertInstanceOf(TerminationRecordEventResultV1.class, record.payload());
    assertEquals("termination-event-a", recordPayload.event().eventId());
    assertEquals(250000L, recordPayload.event().terminationFeeMinorUnits());
    assertEquals(1L, recordClient.observation().sequence());
    assertEquals(NEXT_HASH, recordClient.observation().stateHash());
    assertEquals(recordEventRequest(0L), recordTransport.terminationRequest);

    TransportScript priceTransport = new TransportScript();
    priceTransport.terminationResponse =
        commandResponse("APPLIED", 1L, NEXT_HASH, evaluatePriceResult("CREATED", null, false));
    LiveRuntimeClientV1 priceClient = newClient(priceTransport);
    TerminationCommandResultV1 price = priceClient.terminationCommand(evaluatePriceRequest(0L));
    TerminationEvaluatePriceResultV1 pricePayload =
        assertInstanceOf(TerminationEvaluatePriceResultV1.class, price.payload());
    assertEquals(FIXTURES.recordId, pricePayload.recordId().orElse(""));
    assertEquals(FIXTURES.recordHash, pricePayload.priceRecord().get().recordHash());
    assertEquals(1L, priceClient.observation().sequence());

    TransportScript planTransport = new TransportScript();
    planTransport.terminationResponse =
        commandResponse("APPLIED", 1L, NEXT_HASH, issuePlanResult("CREATED", false));
    LiveRuntimeClientV1 planClient = newClient(planTransport);
    TerminationCommandResultV1 plan = planClient.terminationCommand(issuePlanRequest(0L));
    TerminationIssuePlanResultV1 planPayload =
        assertInstanceOf(TerminationIssuePlanResultV1.class, plan.payload());
    assertEquals(FIXTURES.planId, planPayload.plan().get().planId());
    assertEquals(FIXTURES.recordId, planPayload.priceRecord().get().recordId());
    assertEquals(1L, planClient.observation().sequence());

    TransportScript quoteTransport = new TransportScript();
    quoteTransport.terminationResponse =
        commandResponse("APPLIED", 1L, NEXT_HASH, registerQuoteResult("CREATED"));
    LiveRuntimeClientV1 quoteClient = newClient(quoteTransport);
    TerminationCommandResultV1 quote = quoteClient.terminationCommand(registerQuoteRequest(0L));
    TerminationRegisterQuoteResultV1 quotePayload =
        assertInstanceOf(TerminationRegisterQuoteResultV1.class, quote.payload());
    assertEquals(FIXTURES.quoteId, quotePayload.quoteId());
    assertEquals(FIXTURES.quoteHash, quotePayload.quote().quoteHash());
    assertEquals(1L, quoteClient.observation().sequence());

    TransportScript settleTransport = new TransportScript();
    settleTransport.terminationResponse =
        commandResponse("APPLIED", 1L, NEXT_HASH, settleResult("APPLIED", true, true));
    LiveRuntimeClientV1 settleClient = newClient(settleTransport);
    TerminationCommandResultV1 settle = settleClient.terminationCommand(settleRequest(0L));
    TerminationSettleCommandResultV1 settlePayload =
        assertInstanceOf(TerminationSettleCommandResultV1.class, settle.payload());
    assertEquals(LiveRuntimeClientV1.TerminationSettlementStatusV1.APPLIED, settlePayload.status());
    assertEquals("batch-a", settlePayload.batch().get().batchId());
    assertEquals("cashflow-a", settlePayload.cashflow().get().cashflowId());
    assertEquals("queue-a", settlePayload.queue().get().queueId());
    assertTrue(settlePayload.companySettlement().isPresent());
    assertEquals(1L, settleClient.observation().sequence());
  }

  @Test
  void allFiveWriteActionsReplayWithoutAdvancingObservation() {
    assertReplayUnchanged(
        recordEventRequest(0L),
        commandResponse("REPLAYED", 0L, CURRENT_HASH, recordEventResult("EXISTING")));
    assertReplayUnchanged(
        evaluatePriceRequest(0L),
        commandResponse(
            "REPLAYED", 0L, CURRENT_HASH, evaluatePriceResult("EXISTING", null, false)));
    assertReplayUnchanged(
        issuePlanRequest(0L),
        commandResponse("REPLAYED", 0L, CURRENT_HASH, issuePlanResult("EXISTING", false)));
    assertReplayUnchanged(
        registerQuoteRequest(0L),
        commandResponse("REPLAYED", 0L, CURRENT_HASH, registerQuoteResult("EXISTING")));
    assertReplayUnchanged(
        settleRequest(0L),
        commandResponse("REPLAYED", 0L, CURRENT_HASH, settleResult("REPLAYED", true, false)));
  }

  @Test
  void deferredRejectedAndErrorOutcomesStayAtomic() {
    TransportScript deferredPriceTransport = new TransportScript();
    deferredPriceTransport.terminationResponse =
        commandResponse(
            "APPLIED",
            1L,
            NEXT_HASH,
            evaluatePriceResult("DEFERRED", "\"SAMPLE_INSUFFICIENT\"", true));
    LiveRuntimeClientV1 deferredPriceClient = newClient(deferredPriceTransport);
    TerminationCommandResultV1 deferredPrice =
        deferredPriceClient.terminationCommand(evaluatePriceRequest(0L));
    TerminationEvaluatePriceResultV1 deferredPayload =
        assertInstanceOf(TerminationEvaluatePriceResultV1.class, deferredPrice.payload());
    assertEquals(
        LiveRuntimeClientV1.TerminationPriceRecordOutcomeV1.DEFERRED, deferredPayload.outcome());
    assertEquals(1L, deferredPriceClient.observation().sequence());

    assertNonMutatingRejected(
        evaluatePriceRequest(0L),
        commandResponse(
            "REJECTED",
            0L,
            CURRENT_HASH,
            evaluatePriceResult("REJECTED", "\"INVALID_REQUEST\"", false)));
    assertNonMutatingRejected(
        issuePlanRequest(0L),
        commandResponse("REJECTED", 0L, CURRENT_HASH, issuePlanResult("REJECTED", true)));
    assertNonMutatingRejected(
        settleRequest(0L),
        commandResponse("REJECTED", 0L, CURRENT_HASH, settleResult("REJECTED", false, false)));
    assertNonMutatingRejected(
        settleRequest(0L),
        commandResponse("DEFERRED", 0L, CURRENT_HASH, settleResult("DEFERRED", false, false)));

    TransportScript recordRejectedTransport = new TransportScript();
    recordRejectedTransport.terminationResponse =
        commandResponse("REJECTED", 0L, CURRENT_HASH, recordEventResult("EXISTING"));
    LiveRuntimeClientV1 recordRejectedClient = newClient(recordRejectedTransport);
    assertThrows(
        RuntimeException.class,
        () -> recordRejectedClient.terminationCommand(recordEventRequest(0L)));
    assertEquals(0L, recordRejectedClient.observation().sequence());

    TransportScript quoteRejectedTransport = new TransportScript();
    quoteRejectedTransport.terminationResponse =
        commandResponse("REJECTED", 0L, CURRENT_HASH, registerQuoteResult("EXISTING"));
    LiveRuntimeClientV1 quoteRejectedClient = newClient(quoteRejectedTransport);
    assertThrows(
        RuntimeException.class,
        () -> quoteRejectedClient.terminationCommand(registerQuoteRequest(0L)));
    assertEquals(0L, quoteRejectedClient.observation().sequence());
  }

  @Test
  void readTerminationStateParsesSummaryFullSnapshotAndIdentityQueries() {
    TransportScript summaryTransport = new TransportScript();
    summaryTransport.stateResponse =
        stateResponse(stateResult(false, false, false, false, false, false));
    LiveRuntimeClientV1 summaryClient = newClient(summaryTransport);
    TerminationStateResultV1 summary =
        summaryClient.readTerminationState(
            readStateRequest(0L, null, null, null, null, null, null, false));
    assertEquals(
        LiveRuntimeClientV1.TerminationStateDomainStatusV1.AVAILABLE,
        summary.terminationEvents().status());
    assertEquals(FIXTURES.eventSnapshotStateHash, summary.terminationEvents().stateHash().get());
    assertEquals(FIXTURES.storeSnapshotStateHash, summary.terminationStore().stateHash().get());
    assertFalse(summary.terminationEvents().snapshot().isPresent());
    assertFalse(summary.terminationStore().snapshot().isPresent());
    assertFalse(summary.query().eventRequested());
    assertFalse(summary.query().executionCollectionsPresent());
    assertEquals(0L, summaryClient.observation().sequence());
    assertEquals(CURRENT_HASH, summaryClient.observation().stateHash());

    String fullRequest =
        readStateRequest(
            0L,
            "termination-event-a",
            FIXTURES.recordId,
            FIXTURES.planId,
            FIXTURES.quoteId,
            "account-a",
            FIXTURES.commandIdempotencyKey,
            true);
    TransportScript fullTransport = new TransportScript();
    fullTransport.stateResponse = stateResponse(stateResult(true, true, true, true, true, true));
    LiveRuntimeClientV1 fullClient = newClient(fullTransport);
    TerminationStateResultV1 full = fullClient.readTerminationState(fullRequest);
    assertEquals(fullRequest, fullTransport.stateRequest);
    assertEquals(1, full.terminationEvents().snapshot().get().events().size());
    assertEquals(1, full.terminationStore().snapshot().get().priceRecords().size());
    assertEquals(1, full.terminationStore().snapshot().get().plans().size());
    assertEquals(1, full.terminationStore().snapshot().get().quotes().size());
    assertEquals(1, full.terminationStore().snapshot().get().settlementEntries().size());
    assertEquals("termination-event-a", full.query().event().get().eventId());
    assertEquals(FIXTURES.recordId, full.query().priceRecord().get().recordId());
    assertEquals(FIXTURES.planId, full.query().plan().get().planId());
    assertEquals(FIXTURES.quoteId, full.query().quote().get().quoteId());
    assertTrue(full.query().settlement().get().found());
    assertEquals(
        FIXTURES.commandIdempotencyKey,
        full.query().settlement().get().command().get().idempotencyKey());
    assertTrue(full.query().executionCollectionsPresent());
    assertEquals(1, full.query().queues().size());
    assertEquals(1, full.query().batches().size());
    assertEquals(1, full.query().cashflows().size());
    assertEquals(0L, fullClient.observation().sequence());
    TerminationStateResultV1 repeated = fullClient.readTerminationState(fullRequest);
    assertEquals(repeated.observation().sequence(), full.observation().sequence());
    assertEquals(0L, fullClient.observation().sequence());
  }

  /** 旧 `ledgerTransactionJson`/缺失 `ledgerTransactions` 的响应必须整体拒绝且不推进 observation。 */
  @Test
  void legacyLedgerTransactionFieldsFailClosedWithoutAdvancingObservation() {
    TransportScript commandTransport = new TransportScript();
    String legacyResult =
        settleResult("APPLIED", true, false)
            .replace("\"ledgerTransaction\":", "\"ledgerTransactionJson\":");
    commandTransport.terminationResponse = commandResponse("APPLIED", 1L, NEXT_HASH, legacyResult);
    LiveRuntimeClientV1 commandClient = newClient(commandTransport);
    assertThrows(
        LiveRuntimeClientException.class,
        () -> commandClient.terminationCommand(settleRequest(0L)));
    assertEquals(0L, commandClient.observation().sequence());

    TransportScript stateTransport = new TransportScript();
    String legacyState =
        stateResult(true, true, true, true, true, true)
            .replace("\"ledgerTransactions\":", "\"ledgerTransactionsLegacy\":");
    stateTransport.stateResponse = stateResponse(legacyState);
    LiveRuntimeClientV1 stateClient = newClient(stateTransport);
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            stateClient.readTerminationState(
                readStateRequest(
                    0L,
                    "termination-event-a",
                    FIXTURES.recordId,
                    FIXTURES.planId,
                    FIXTURES.quoteId,
                    "account-a",
                    FIXTURES.commandIdempotencyKey,
                    true)));
    assertEquals(0L, stateClient.observation().sequence());
  }

  @Test
  void readTerminationStateHandlesNotFoundAndEmptyDomains() {
    TransportScript missingTransport = new TransportScript();
    missingTransport.stateResponse = stateResponse(missingStateResult());
    LiveRuntimeClientV1 missingClient = newClient(missingTransport);
    TerminationStateResultV1 missing =
        missingClient.readTerminationState(
            readStateRequest(
                0L, "missing-event", "missing-record", null, null, null, "missing-key", false));
    assertTrue(missing.query().eventRequested());
    assertFalse(missing.query().event().isPresent());
    assertTrue(missing.query().priceRecordRequested());
    assertFalse(missing.query().priceRecord().isPresent());
    assertTrue(missing.query().settlement().isPresent());
    assertFalse(missing.query().settlement().get().found());
    assertFalse(missing.query().executionCollectionsPresent());

    TransportScript emptyTransport = new TransportScript();
    emptyTransport.stateResponse = stateResponse(emptyStateResult());
    LiveRuntimeClientV1 emptyClient = newClient(emptyTransport);
    TerminationStateResultV1 empty =
        emptyClient.readTerminationState(
            readStateRequest(0L, null, null, null, null, null, null, true));
    assertEquals(
        LiveRuntimeClientV1.TerminationStateDomainStatusV1.EMPTY,
        empty.terminationEvents().status());
    assertEquals(0L, empty.terminationEvents().count());
    assertFalse(empty.terminationEvents().snapshot().isPresent());
    assertEquals(0L, empty.terminationStore().counts().priceRecords());
    assertEquals(0L, emptyClient.observation().sequence());
  }

  @Test
  void strictCommandParsingRejectsShapeHandleObservationAndStatusViolations() {
    String valid = recordEventResult("CREATED");
    assertCommandRejected(
        commandResponse(
            "APPLIED", 1L, NEXT_HASH, insertBeforeClose(valid, ",\"unexpected\":true")));
    assertCommandRejected(
        commandResponse(
            "APPLIED",
            1L,
            NEXT_HASH,
            valid.replace(
                "\"action\":\"RECORD_EVENT\",",
                "\"action\":\"RECORD_EVENT\",\"action\":\"RECORD_EVENT\",")));
    assertCommandRejected(
        commandResponse(
            "APPLIED",
            1L,
            NEXT_HASH,
            valid.replace(",\"terminationStoreStateHash\":\"" + STORE_HASH + "\"", "")));
    assertCommandRejected(
        commandResponse("APPLIED", 1L, NEXT_HASH, valid)
            .replace("\"handleId\":41", "\"handleId\":42"));
    assertCommandRejected(commandResponse("APPLIED", 0L, NEXT_HASH, valid));
    assertCommandRejected(commandResponse("APPLIED", 1L, CURRENT_HASH, valid));
    assertCommandRejected(
        commandResponse("APPLIED", 1L, NEXT_HASH, valid)
            .replace(
                "\"dayId\":1,\"tick\":5,\"ledgerTick\":7",
                "\"dayId\":2,\"tick\":5,\"ledgerTick\":7"));
    assertCommandRejected(
        commandResponse("APPLIED", 1L, NEXT_HASH, valid)
            .replace(
                "\"dayId\":1,\"tick\":5,\"ledgerTick\":7",
                "\"dayId\":1,\"tick\":6,\"ledgerTick\":7"));
    assertCommandRejected(
        commandResponse("APPLIED", 1L, NEXT_HASH, valid)
            .replace(
                "\"dayId\":1,\"tick\":5,\"ledgerTick\":7",
                "\"dayId\":1,\"tick\":5,\"ledgerTick\":8"));
    assertCommandRejected(
        commandResponse("APPLIED", 1L, NEXT_HASH, valid).replace(GENERATION, "0000000002"));

    String planResult = issuePlanResult("CREATED", false);
    assertCommandRejected(
        issuePlanRequest(0L),
        commandResponse(
            "APPLIED",
            1L,
            NEXT_HASH,
            issuePlanResultWithPlanJson(
                insertBeforeClose(FIXTURES.planJson, ",\"unexpected\":true"))));

    assertCommandRejected(commandResponse("APPLIED", 1L, NEXT_HASH, recordEventResult("EXISTING")));
    assertCommandRejected(
        commandResponse("REPLAYED", 1L, CURRENT_HASH, recordEventResult("EXISTING")));
    assertCommandRejected(
        evaluatePriceRequest(0L),
        commandResponse(
            "APPLIED",
            1L,
            NEXT_HASH,
            evaluatePriceResult("CREATED", null, false)
                .replace(FIXTURES.recordHash, FIXTURES.recordHash.toUpperCase())));
    assertCommandRejected(
        commandResponse("REJECTED", 0L, CURRENT_HASH, recordEventResult("CREATED")));
    assertCommandRejected(
        evaluatePriceRequest(0L),
        commandResponse(
            "REJECTED",
            0L,
            NEXT_HASH,
            evaluatePriceResult("REJECTED", "\"INVALID_REQUEST\"", false)));
    assertCommandRejected(
        issuePlanRequest(0L),
        commandResponse(
            "APPLIED",
            1L,
            NEXT_HASH,
            planResult.replace("\"outcome\":\"CREATED\"", "\"outcome\":\"REJECTED\"")));
  }

  @Test
  void strictStateParsingRejectsSnapshotQueryAndObservationViolations() {
    String valid = stateResult(true, true, true, true, true, true);
    assertStateRejected(stateResponse(valid).replace("\"sequence\":0", "\"sequence\":1"));
    assertStateRejected(stateResponse(valid).replaceFirst("\"dayId\":1", "\"dayId\":2"));
    assertStateRejected(stateResponse(valid).replaceFirst("\"tick\":5", "\"tick\":6"));
    assertStateRejected(stateResponse(valid).replaceFirst("\"ledgerTick\":7", "\"ledgerTick\":8"));
    assertStateRejected(stateResponse(valid).replaceFirst("\"handleId\":41", "\"handleId\":42"));
    assertStateRejected(
        stateResponse(valid.replaceFirst(FIXTURES.storeSnapshotStateHash, repeat('0'))));
    assertStateRejected(
        stateResponse(
            valid.replace(
                "\"priceRecords\":1,\"plans\":1,\"settlementEntries\":1,\"queues\":1,"
                    + "\"batches\":1,\"cashflows\":1,\"quotes\":1",
                "\"priceRecords\":2,\"plans\":1,\"settlementEntries\":1,\"queues\":1,"
                    + "\"batches\":1,\"cashflows\":1,\"quotes\":1")));
    assertStateRejected(stateResponse(insertInsideQuery(valid, ",\"unexpected\":null")));
    assertStateRejected(stateResponse(stateResult(false, true, true, true, true, true)));
    String storeWithUnknown = insertBeforeClose(FIXTURES.storeSnapshotJson, ",\"unexpected\":true");
    assertStateRejected(
        stateResponse(
            valid.replace(escapeJson(FIXTURES.storeSnapshotJson), escapeJson(storeWithUnknown))));
    assertStateRejected(
        stateResponse(
            valid.replace(
                "\"event\":{\"eventId\":\"termination-event-a\"",
                "\"event\":{\"eventId\":\"termination-event-b\"")));
  }

  @Test
  void requestFenceErrorContractAndTransportFailuresPreserveObservation() {
    TransportScript staleTransport = new TransportScript();
    LiveRuntimeClientV1 staleClient = newClient(staleTransport);
    LiveRuntimeClientException stale =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> staleClient.terminationCommand(recordEventRequest(1L)));
    assertEquals(LiveRuntimeClientV1.STATE_FENCE_DIAGNOSTIC, stale.diagnosticCode());
    assertEquals(0, staleTransport.terminationCalls);
    assertEquals(0L, staleClient.observation().sequence());

    TransportScript staleReadTransport = new TransportScript();
    LiveRuntimeClientV1 staleReadClient = newClient(staleReadTransport);
    LiveRuntimeClientException staleRead =
        assertThrows(
            LiveRuntimeClientException.class,
            () ->
                staleReadClient.readTerminationState(
                    readStateRequest(1L, null, null, null, null, null, null, false)));
    assertEquals(LiveRuntimeClientV1.STATE_FENCE_DIAGNOSTIC, staleRead.diagnosticCode());
    assertEquals(0, staleReadTransport.stateCalls);
    assertEquals(0L, staleReadClient.observation().sequence());

    TransportScript malformedTransport = new TransportScript();
    LiveRuntimeClientV1 malformedClient = newClient(malformedTransport);
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            malformedClient.terminationCommand(
                insertBeforeClose(recordEventRequest(0L), ",\"unexpected\":true")));
    assertEquals(0, malformedTransport.terminationCalls);

    TransportScript quoteMalformedTransport = new TransportScript();
    LiveRuntimeClientV1 quoteMalformedClient = newClient(quoteMalformedTransport);
    String malformedQuote =
        registerQuoteRequest(0L)
            .replace(
                escapeJson(FIXTURES.quoteJson),
                escapeJson(insertBeforeClose(FIXTURES.quoteJson, ",\"unexpected\":true")));
    assertThrows(
        LiveRuntimeClientException.class,
        () -> quoteMalformedClient.terminationCommand(malformedQuote));
    assertEquals(0, quoteMalformedTransport.terminationCalls);

    TransportScript errorTransport = new TransportScript();
    errorTransport.terminationResponse = errorResponse();
    LiveRuntimeClientV1 errorClient = newClient(errorTransport);
    LiveRuntimeClientException error =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> errorClient.terminationCommand(recordEventRequest(0L)));
    assertEquals("SXB-LIVE-COMMAND", error.diagnosticCode());
    assertEquals("ERROR", error.severity());
    assertEquals("RECOVERABLE", error.recoverability());
    assertTrue(error.retryable());
    assertEquals("sxb-op-termination", error.operationId());
    assertTrue(error.isRecoverableCommandFailure());
    assertEquals(0L, errorClient.observation().sequence());

    TransportScript malformedErrorTransport = new TransportScript();
    malformedErrorTransport.stateResponse =
        errorResponse().replace(",\"operationId\":\"sxb-op-termination\"", "");
    LiveRuntimeClientV1 malformedErrorClient = newClient(malformedErrorTransport);
    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            malformedErrorClient.readTerminationState(
                readStateRequest(0L, null, null, null, null, null, null, false)));
    assertEquals(0L, malformedErrorClient.observation().sequence());

    TransportScript failedTransport = new TransportScript();
    failedTransport.failTermination = true;
    LiveRuntimeClientV1 failedClient = newClient(failedTransport);
    LiveRuntimeClientException transportFailure =
        assertThrows(
            LiveRuntimeClientException.class,
            () -> failedClient.terminationCommand(recordEventRequest(0L)));
    assertEquals(LiveRuntimeClientV1.TRANSPORT_DIAGNOSTIC, transportFailure.diagnosticCode());
    assertEquals("FATAL", transportFailure.recoverability());
    assertEquals(0L, failedClient.observation().sequence());
  }

  private static void assertReplayUnchanged(String request, String response) {
    TransportScript transport = new TransportScript();
    transport.terminationResponse = response;
    LiveRuntimeClientV1 client = newClient(transport);
    TerminationCommandResultV1 result = client.terminationCommand(request);
    assertEquals(TerminationCommandStatusV1.REPLAYED, result.status());
    assertTrue(result.replayed());
    assertFalse(result.applied());
    assertEquals(0L, client.observation().sequence());
    assertEquals(CURRENT_HASH, client.observation().stateHash());
    assertEquals(1, transport.terminationCalls);
  }

  private static void assertNonMutatingRejected(String request, String response) {
    TransportScript transport = new TransportScript();
    transport.terminationResponse = response;
    LiveRuntimeClientV1 client = newClient(transport);
    TerminationCommandResultV1 result = client.terminationCommand(request);
    assertTrue(result.rejected() || result.deferred());
    assertEquals(0L, client.observation().sequence());
    assertEquals(CURRENT_HASH, client.observation().stateHash());
  }

  private static void assertCommandRejected(String response) {
    assertCommandRejected(recordEventRequest(0L), response);
  }

  private static void assertCommandRejected(String request, String response) {
    TransportScript transport = new TransportScript();
    transport.terminationResponse = response;
    LiveRuntimeClientV1 client = newClient(transport);
    assertThrows(RuntimeException.class, () -> client.terminationCommand(request));
    assertEquals(0L, client.observation().sequence());
    assertEquals(CURRENT_HASH, client.observation().stateHash());
  }

  private static void assertStateRejected(String response) {
    TransportScript transport = new TransportScript();
    transport.stateResponse = response;
    LiveRuntimeClientV1 client = newClient(transport);
    assertThrows(
        RuntimeException.class,
        () ->
            client.readTerminationState(
                readStateRequest(
                    0L,
                    "termination-event-a",
                    FIXTURES.recordId,
                    FIXTURES.planId,
                    FIXTURES.quoteId,
                    "account-a",
                    FIXTURES.commandIdempotencyKey,
                    true)));
    assertEquals(0L, client.observation().sequence());
    assertEquals(CURRENT_HASH, client.observation().stateHash());
  }

  private static LiveRuntimeClientV1 newClient(TransportScript script) {
    Transport transport =
        (Transport)
            Proxy.newProxyInstance(
                LiveRuntimeClientV1.class.getClassLoader(),
                new Class<?>[] {Transport.class},
                script);
    return LiveRuntimeClientV1.initialize("{}", transport);
  }

  private static String recordEventRequest(long sequence) {
    return "{\"schemaVersion\":1,\"expectedGeneration\":\""
        + GENERATION
        + "\",\"expectedSequence\":"
        + sequence
        + ",\"action\":\"RECORD_EVENT\",\"eventId\":\"termination-event-a\","
        + "\"idempotencyKey\":\"termination-key-a\",\"companyId\":\"company-a\","
        + "\"instrumentId\":\"equity:a\",\"kind\":\"STOCK_DELIST\",\"gameDay\":12,"
        + "\"companyStateHash\":\""
        + repeat('a')
        + "\",\"sourceEvidenceHash\":\""
        + repeat('b')
        + "\",\"feePolicyHash\":\""
        + repeat('c')
        + "\",\"terminationFeeMinorUnits\":250000}";
  }

  private static String evaluatePriceRequest(long sequence) {
    return "{\"schemaVersion\":1,\"expectedGeneration\":\""
        + GENERATION
        + "\",\"expectedSequence\":"
        + sequence
        + ",\"action\":\"EVALUATE_PRICE\",\"request\":{\"terminationEventId\":\"termination-event-a\","
        + "\"instrumentId\":\"equity:a\",\"gameDay\":12,\"collectionEndGameDay\":12,"
        + "\"recordStateGeneration\":1,\"createdTick\":100},\"policy\":{\"policyId\":\"policy-a\","
        + "\"policyVersion\":1,\"terminationKind\":\"STOCK_DELIST\",\"valueKind\":\"OFFICIAL_CLOSE\","
        + "\"targetWindowDays\":1,\"minimumCertifiedDays\":1,\"maxLatestSnapshotAgeDays\":30,"
        + "\"maxDeferredCollectionDays\":30,\"medianRule\":\"LOWER_CENTER\",\"priceQuantumRaw\":1,"
        + "\"fallback\":\"DEFER\",\"algorithmVersion\":\"median-v1\"},\"history\":{"
        + "\"instrumentId\":\"equity:a\",\"throughGameDay\":12,\"status\":\"COMPLETE\","
        + "\"samples\":[{\"snapshotId\":\"snapshot-a\",\"gameDay\":12,\"officialCloseRaw\":100000,"
        + "\"committedTick\":1,\"stateVersion\":1,\"sourceHash\":\""
        + repeat('c')
        + "\",\"certified\":true}]}}";
  }

  private static String issuePlanRequest(long sequence) {
    return "{\"schemaVersion\":1,\"expectedGeneration\":\""
        + GENERATION
        + "\",\"expectedSequence\":"
        + sequence
        + ",\"action\":\"ISSUE_PLAN\",\"request\":{\"terminationEventId\":\"termination-event-a\","
        + "\"priceRecordId\":\""
        + FIXTURES.recordId
        + "\",\"planPolicyVersion\":1,\"feePolicy\":{\"feePolicyId\":\"fee-a\",\"feePolicyVersion\":1,"
        + "\"settlementFeeRatePpm\":1000,\"fixedFeeMinorUnits\":20000,"
        + "\"explicitTerminationHaircutMinorUnits\":10000},\"budgetPolicyId\":\"budget-a\","
        + "\"budgetPolicyVersion\":1,\"budgetPolicyHash\":\""
        + repeat('d')
        + "\",\"issuedTick\":200,\"stateGeneration\":1}}";
  }

  private static String registerQuoteRequest(long sequence) {
    return "{\"schemaVersion\":1,\"expectedGeneration\":\""
        + GENERATION
        + "\",\"expectedSequence\":"
        + sequence
        + ",\"action\":\"REGISTER_QUOTE\",\"quoteJson\":\""
        + escapeJson(FIXTURES.quoteJson)
        + "\"}";
  }

  private static String settleRequest(long sequence) {
    return "{\"schemaVersion\":1,\"expectedGeneration\":\""
        + GENERATION
        + "\",\"expectedSequence\":"
        + sequence
        + ",\"action\":\"SETTLE\",\"commandJson\":\""
        + escapeJson(FIXTURES.commandJson)
        + "\"}";
  }

  private static String readStateRequest(
      long sequence,
      String eventId,
      String priceRecordId,
      String planId,
      String quoteId,
      String accountId,
      String settlementKey,
      boolean includeSnapshots) {
    StringBuilder value = new StringBuilder();
    value
        .append("{\"schemaVersion\":1,\"expectedGeneration\":\"")
        .append(GENERATION)
        .append("\",\"expectedSequence\":")
        .append(sequence);
    appendOptionalText(value, "eventId", eventId);
    appendOptionalText(value, "priceRecordId", priceRecordId);
    appendOptionalText(value, "planId", planId);
    appendOptionalText(value, "quoteId", quoteId);
    appendOptionalText(value, "accountId", accountId);
    appendOptionalText(value, "settlementIdempotencyKey", settlementKey);
    value.append(",\"includeSnapshots\":").append(includeSnapshots).append('}');
    return value.toString();
  }

  private static void appendOptionalText(StringBuilder target, String key, String value) {
    if (value != null) {
      target.append(",\"").append(key).append("\":\"").append(escapeJson(value)).append('"');
    }
  }

  private static String recordEventResult(String outcome) {
    return "{\"action\":\"RECORD_EVENT\",\"outcome\":\""
        + outcome
        + "\",\"event\":{\"eventId\":\"termination-event-a\",\"idempotencyKey\":\"termination-key-a\","
        + "\"companyId\":\"company-a\",\"instrumentId\":\"equity:a\",\"kind\":\"STOCK_DELIST\","
        + "\"gameDay\":12,\"companyStateHash\":\""
        + repeat('a')
        + "\",\"sourceEvidenceHash\":\""
        + repeat('b')
        + "\",\"feePolicyHash\":\""
        + repeat('c')
        + "\",\"terminationFeeMinorUnits\":250000,\"eventHash\":\""
        + "d364c97e3902d51bb2b022cee25c56f8eaedf9623c395ef0b3819dbe60615832\"},"
        + "\"terminationEventsStateHash\":\""
        + EVENTS_HASH
        + "\",\"terminationStoreStateHash\":\""
        + STORE_HASH
        + "\"}";
  }

  private static String evaluatePriceResult(
      String outcome, String reasonCodeJson, boolean deferredRecord) {
    String recordJson =
        deferredRecord ? FIXTURES.deferredPriceRecordJson : FIXTURES.priceRecordJson;
    String recordId = deferredRecord ? FIXTURES.deferredRecordId : FIXTURES.recordId;
    String recordHash = deferredRecord ? FIXTURES.deferredRecordHash : FIXTURES.recordHash;
    String recordStatus = deferredRecord ? "DEFERRED" : "CERTIFIED";
    boolean includeRecord = !"REJECTED".equals(outcome);
    return "{\"action\":\"EVALUATE_PRICE\",\"outcome\":\""
        + outcome
        + "\",\"reasonCode\":"
        + (reasonCodeJson == null ? "null" : reasonCodeJson)
        + ",\"recordId\":"
        + (includeRecord ? "\"" + recordId + "\"" : "null")
        + ",\"recordHash\":"
        + (includeRecord ? "\"" + recordHash + "\"" : "null")
        + ",\"recordVersion\":"
        + (includeRecord ? "1" : "null")
        + ",\"recordStatus\":"
        + (includeRecord ? "\"" + recordStatus + "\"" : "null")
        + ",\"exactCandidateKey\":"
        + (includeRecord ? "\"candidate-a\"" : "null")
        + ",\"priceRecordJson\":"
        + (includeRecord ? "\"" + escapeJson(recordJson) + "\"" : "null")
        + ",\"terminationStoreStateHash\":\""
        + STORE_HASH
        + "\"}";
  }

  private static String issuePlanResult(String outcome, boolean rejected) {
    return issuePlanResultWithPlanJson(FIXTURES.planJson, outcome, rejected);
  }

  private static String issuePlanResultWithPlanJson(String planJson) {
    return issuePlanResultWithPlanJson(planJson, "CREATED", false);
  }

  private static String issuePlanResultWithPlanJson(
      String planJson, String outcome, boolean rejected) {
    return "{\"action\":\"ISSUE_PLAN\",\"outcome\":\""
        + outcome
        + "\",\"planId\":"
        + (rejected ? "null" : "\"" + FIXTURES.planId + "\"")
        + ",\"planHash\":"
        + (rejected ? "null" : "\"" + FIXTURES.planHash + "\"")
        + ",\"planJson\":"
        + (rejected ? "null" : "\"" + escapeJson(planJson) + "\"")
        + ",\"priceRecordJson\":"
        + (rejected ? "null" : "\"" + escapeJson(FIXTURES.priceRecordJson) + "\"")
        + ",\"terminationStoreStateHash\":\""
        + STORE_HASH
        + "\"}";
  }

  private static String registerQuoteResult(String outcome) {
    return "{\"action\":\"REGISTER_QUOTE\",\"outcome\":\""
        + outcome
        + "\",\"quoteId\":\""
        + FIXTURES.quoteId
        + "\",\"quoteHash\":\""
        + FIXTURES.quoteHash
        + "\",\"planId\":\""
        + FIXTURES.planId
        + "\",\"quoteJson\":\""
        + escapeJson(FIXTURES.quoteJson)
        + "\",\"terminationStoreStateHash\":\""
        + STORE_HASH
        + "\"}";
  }

  private static String settleResult(
      String status, boolean successPayload, boolean companySettlementPresent) {
    String resultJson;
    if ("APPLIED".equals(status) || "REPLAYED".equals(status)) {
      resultJson = FIXTURES.appliedResultJson.replace("\"APPLIED\"", "\"" + status + "\"");
    } else if ("DEFERRED".equals(status)) {
      resultJson =
          "{\"status\":\"DEFERRED\",\"batch_id\":null,\"cashflow_id\":null,\"queue_id\":null,"
              + "\"reason_code\":\"NO_LIQUIDITY\",\"recovery_evidence\":null}";
    } else {
      resultJson =
          "{\"status\":\"REJECTED\",\"batch_id\":null,\"cashflow_id\":null,\"queue_id\":null,"
              + "\"reason_code\":\"ACTIVE_ORDERS\",\"recovery_evidence\":null}";
    }
    String reasonCode =
        "DEFERRED".equals(status)
            ? "\"NO_LIQUIDITY\""
            : ("REJECTED".equals(status) ? "\"ACTIVE_ORDERS\"" : "null");
    String companySettlement =
        successPayload && companySettlementPresent
            ? "{\"companyId\":\""
                + FIXTURES.commandCompanyId
                + "\",\"expectedCompanyStateHash\":\""
                + FIXTURES.commandExpectedCompanyStateHash
                + "\",\"cashflowId\":\"cashflow-a\",\"cashflowPayloadHash\":\""
                + FIXTURES.cashflowPayloadHash
                + "\",\"settlementGameDay\":12}"
            : "null";
    return "{\"action\":\"SETTLE\",\"status\":\""
        + status
        + "\",\"reasonCode\":"
        + reasonCode
        + ",\"recoveryEvidence\":null,\"commandIdempotencyKey\":\""
        + FIXTURES.commandIdempotencyKey
        + "\",\"settlementCommandJson\":\""
        + escapeJson(FIXTURES.commandJson)
        + "\",\"settlementResultJson\":\""
        + escapeJson(resultJson)
        + "\",\"batchId\":"
        + (successPayload ? "\"batch-a\"" : "null")
        + ",\"cashflowId\":"
        + (successPayload ? "\"cashflow-a\"" : "null")
        + ",\"queueId\":"
        + (successPayload ? "\"queue-a\"" : "null")
        + ",\"ledgerTransactionId\":"
        + (successPayload ? "\"" + FIXTURES.ledgerTransactionId + "\"" : "null")
        + ",\"ledgerTransaction\":"
        + (successPayload ? FIXTURES.ledgerTransactionWireJson : "null")
        + ",\"batchJson\":"
        + (successPayload ? "\"" + escapeJson(FIXTURES.batchJson) + "\"" : "null")
        + ",\"cashflowJson\":"
        + (successPayload ? "\"" + escapeJson(FIXTURES.cashflowJson) + "\"" : "null")
        + ",\"queueJson\":"
        + (successPayload ? "\"" + escapeJson(FIXTURES.queueJson) + "\"" : "null")
        + ",\"companySettlement\":"
        + companySettlement
        + ",\"companyDayStateHash\":"
        + (successPayload ? "\"" + COMPANY_DAY_HASH + "\"" : "null")
        + ",\"terminationStoreStateHash\":\""
        + STORE_HASH
        + "\"}";
  }

  private static String stateResult(
      boolean includeSnapshots,
      boolean includeEventQuery,
      boolean includePriceQuery,
      boolean includePlanQuery,
      boolean includeQuoteQuery,
      boolean includeSettlementQuery) {
    String query =
        stateQuery(
            includeEventQuery,
            includePriceQuery,
            includePlanQuery,
            includeQuoteQuery,
            includeSettlementQuery);
    return "{\"schemaVersion\":1,\"terminationEvents\":{\"status\":\"AVAILABLE\",\"stateHash\":\""
        + FIXTURES.eventSnapshotStateHash
        + "\",\"count\":1,\"snapshotJson\":"
        + (includeSnapshots ? "\"" + escapeJson(FIXTURES.eventSnapshotJson) + "\"" : "null")
        + "},\"terminationStore\":{\"status\":\"AVAILABLE\",\"stateHash\":\""
        + FIXTURES.storeSnapshotStateHash
        + "\",\"counts\":{\"priceRecords\":1,\"plans\":1,\"settlementEntries\":1,"
        + "\"queues\":1,\"batches\":1,\"cashflows\":1,\"quotes\":1},\"snapshotJson\":"
        + (includeSnapshots ? "\"" + escapeJson(FIXTURES.storeSnapshotJson) + "\"" : "null")
        + ",\"ledgerTransactions\":"
        + (includeSnapshots ? "[" + FIXTURES.ledgerTransactionWireJson + "]" : "null")
        + "},\"companyDayStateHash\":\""
        + COMPANY_DAY_HASH
        + "\",\"query\":"
        + query
        + "}";
  }

  private static String stateQuery(
      boolean event, boolean price, boolean plan, boolean quote, boolean settlement) {
    StringBuilder value = new StringBuilder("{");
    boolean first = true;
    if (event) {
      value.append("\"event\":").append(recordEventObject());
      first = false;
    }
    if (price) {
      appendQueryString(value, "priceRecordJson", FIXTURES.priceRecordJson, first);
      first = false;
    }
    if (plan) {
      appendQueryString(value, "planJson", FIXTURES.planJson, first);
      first = false;
    }
    if (quote) {
      appendQueryString(value, "quoteJson", FIXTURES.quoteJson, first);
      first = false;
    }
    if (settlement) {
      if (!first) {
        value.append(',');
      }
      value
          .append("\"settlement\":{\"found\":true,\"commandJson\":\"")
          .append(escapeJson(FIXTURES.commandJson))
          .append("\",\"resultJson\":\"")
          .append(escapeJson(FIXTURES.appliedResultJson))
          .append("\"}");
      first = false;
    }
    boolean execution = price && plan && quote && settlement;
    if (execution) {
      if (!first) {
        value.append(',');
      }
      value
          .append("\"queueJson\":[\"")
          .append(escapeJson(FIXTURES.queueJson))
          .append("\"],\"batchJson\":[\"")
          .append(escapeJson(FIXTURES.batchJson))
          .append("\"],\"cashflowJson\":[\"")
          .append(escapeJson(FIXTURES.cashflowJson))
          .append("\"],\"ledgerTransactions\":[")
          .append(FIXTURES.ledgerTransactionWireJson)
          .append("]");
    }
    value.append('}');
    return value.toString();
  }

  private static void appendQueryString(
      StringBuilder target, String key, String value, boolean first) {
    if (!first) {
      target.append(',');
    }
    target.append('"').append(key).append("\":\"").append(escapeJson(value)).append('"');
  }

  private static String recordEventObject() {
    return "{\"eventId\":\"termination-event-a\",\"idempotencyKey\":\"termination-key-a\","
        + "\"companyId\":\"company-a\",\"instrumentId\":\"equity:a\",\"kind\":\"STOCK_DELIST\","
        + "\"gameDay\":12,\"companyStateHash\":\""
        + repeat('a')
        + "\",\"sourceEvidenceHash\":\""
        + repeat('b')
        + "\",\"feePolicyHash\":\""
        + repeat('c')
        + "\",\"terminationFeeMinorUnits\":250000,"
        + "\"eventHash\":\"d364c97e3902d51bb2b022cee25c56f8eaedf9623c395ef0b3819dbe60615832\"}";
  }

  private static String emptyStateResult() {
    return "{\"schemaVersion\":1,\"terminationEvents\":{\"status\":\"EMPTY\",\"stateHash\":null,"
        + "\"count\":0,\"snapshotJson\":null},\"terminationStore\":{\"status\":\"EMPTY\","
        + "\"stateHash\":null,\"counts\":{\"priceRecords\":0,\"plans\":0,\"settlementEntries\":0,"
        + "\"queues\":0,\"batches\":0,\"cashflows\":0,\"quotes\":0},\"snapshotJson\":null,"
        + "\"ledgerTransactions\":null},"
        + "\"companyDayStateHash\":null,\"query\":{}}";
  }

  private static String missingStateResult() {
    return "{\"schemaVersion\":1,\"terminationEvents\":{\"status\":\"AVAILABLE\",\"stateHash\":\""
        + FIXTURES.eventSnapshotStateHash
        + "\",\"count\":1,\"snapshotJson\":null},\"terminationStore\":{\"status\":\"AVAILABLE\","
        + "\"stateHash\":\""
        + FIXTURES.storeSnapshotStateHash
        + "\",\"counts\":{\"priceRecords\":1,\"plans\":1,\"settlementEntries\":1,\"queues\":1,"
        + "\"batches\":1,\"cashflows\":1,\"quotes\":1},\"snapshotJson\":null,"
        + "\"ledgerTransactions\":null},"
        + "\"companyDayStateHash\":\""
        + COMPANY_DAY_HASH
        + "\",\"query\":{\"event\":null,\"priceRecordJson\":null,\"settlement\":"
        + "{\"found\":false,\"commandJson\":null,\"resultJson\":null}}}";
  }

  private static String commandResponse(
      String status, long sequence, String stateHash, String resultJson) {
    String diagnosticCode = "REJECTED".equals(status) ? "\"SXB-LIVE-COMMAND-REJECTED\"" : "null";
    return envelope(status, 41L, sequence, stateHash, diagnosticCode, "null", resultJson);
  }

  private static String stateResponse(String resultJson) {
    return envelope("TERMINATION_STATE", 41L, 0L, CURRENT_HASH, "null", "null", resultJson);
  }

  private static String envelope(
      String status,
      Long handleId,
      long sequence,
      String stateHash,
      String diagnosticCode,
      String diagnostic,
      String resultJson) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":"
        + diagnosticCode
        + ",\"diagnostic\":"
        + diagnostic
        + ",\"handleId\":"
        + handleId
        + ",\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION
        + "\",\"dayId\":1,\"tick\":5,\"ledgerTick\":7,\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + resultJson
        + ",\"snapshotJson\":null}";
  }

  private static String errorResponse() {
    return "{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-LIVE-COMMAND\","
        + "\"diagnostic\":\"termination command failed\",\"handleId\":null,\"sequence\":null,"
        + "\"generation\":null,\"dayId\":null,\"tick\":null,\"ledgerTick\":null,"
        + "\"stateHash\":null,\"result\":null,\"snapshotJson\":null,\"severity\":\"ERROR\","
        + "\"recoverability\":\"RECOVERABLE\",\"retryable\":true,"
        + "\"playerMessageKey\":\"sxb.error.ui.stale_snapshot\","
        + "\"operationId\":\"sxb-op-termination\",\"domainReasonCode\":\"STALE_VERSION\"}";
  }

  private static String insertBeforeClose(String json, String inserted) {
    return json.substring(0, json.length() - 1) + inserted + "}";
  }

  private static String insertInsideQuery(String result, String inserted) {
    int index = result.indexOf("\"query\":{");
    if (index < 0) {
      throw new IllegalStateException("query object is absent");
    }
    int insertion = index + "\"query\":{".length();
    String value = inserted.startsWith(",") ? inserted.substring(1) : inserted;
    String rest = result.substring(insertion);
    return result.substring(0, insertion) + value + (rest.startsWith("}") ? "" : ",") + rest;
  }

  private static String escapeJson(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }

  private static String fixture(String name) {
    Path path = Paths.get("rust", "fixtures", "settlement", name);
    try {
      return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).trim();
    } catch (IOException exception) {
      throw new IllegalStateException("failed to read fixture " + path, exception);
    }
  }

  private static final class FixtureV1 {
    private final String storeSnapshotJson;
    private final String eventSnapshotJson;
    private final String eventSnapshotStateHash;
    private final String storeSnapshotStateHash;
    private final String quoteJson;
    private final String priceRecordJson;
    private final String deferredPriceRecordJson;
    private final String planJson;
    private final String queueJson;
    private final String batchJson;
    private final String cashflowJson;
    private final String commandJson;
    private final String appliedResultJson;
    private final String commandIdempotencyKey;
    private final String commandCompanyId;
    private final String commandExpectedCompanyStateHash;
    private final String recordId;
    private final String recordHash;
    private final String deferredRecordId;
    private final String deferredRecordHash;
    private final String planId;
    private final String planHash;
    private final String quoteId;
    private final String quoteHash;
    private final String cashflowPayloadHash;
    private final String ledgerTransactionId;
    private final String ledgerTransactionWireJson;

    private FixtureV1(
        String storeSnapshotJson,
        String eventSnapshotJson,
        String eventSnapshotStateHash,
        String storeSnapshotStateHash,
        String quoteJson,
        String priceRecordJson,
        String deferredPriceRecordJson,
        String planJson,
        String queueJson,
        String batchJson,
        String cashflowJson,
        String commandJson,
        String appliedResultJson,
        String commandIdempotencyKey,
        String commandCompanyId,
        String commandExpectedCompanyStateHash,
        String recordId,
        String recordHash,
        String deferredRecordId,
        String deferredRecordHash,
        String planId,
        String planHash,
        String quoteId,
        String quoteHash,
        String cashflowPayloadHash,
        String ledgerTransactionId,
        String ledgerTransactionWireJson) {
      this.storeSnapshotJson = storeSnapshotJson;
      this.eventSnapshotJson = eventSnapshotJson;
      this.eventSnapshotStateHash = eventSnapshotStateHash;
      this.storeSnapshotStateHash = storeSnapshotStateHash;
      this.quoteJson = quoteJson;
      this.priceRecordJson = priceRecordJson;
      this.deferredPriceRecordJson = deferredPriceRecordJson;
      this.planJson = planJson;
      this.queueJson = queueJson;
      this.batchJson = batchJson;
      this.cashflowJson = cashflowJson;
      this.commandJson = commandJson;
      this.appliedResultJson = appliedResultJson;
      this.commandIdempotencyKey = commandIdempotencyKey;
      this.commandCompanyId = commandCompanyId;
      this.commandExpectedCompanyStateHash = commandExpectedCompanyStateHash;
      this.recordId = recordId;
      this.recordHash = recordHash;
      this.deferredRecordId = deferredRecordId;
      this.deferredRecordHash = deferredRecordHash;
      this.planId = planId;
      this.planHash = planHash;
      this.quoteId = quoteId;
      this.quoteHash = quoteHash;
      this.cashflowPayloadHash = cashflowPayloadHash;
      this.ledgerTransactionId = ledgerTransactionId;
      this.ledgerTransactionWireJson = ledgerTransactionWireJson;
    }

    private static FixtureV1 load() {
      String storeSnapshotJson = fixture("termination-store-snapshot-v1.json");
      String eventSnapshotJson = fixture("termination-event-snapshot-v1.json");
      String deferredPriceRecordJson = fixture("termination-price-record-v1.json");
      Map<String, Object> store = StrictJson.parseObject(storeSnapshotJson);
      Map<String, Object> eventSnapshot = StrictJson.parseObject(eventSnapshotJson);
      String quoteJson = firstString(store, "quotes");
      String priceRecordJson = firstString(store, "price_records");
      String planJson = firstString(store, "plans");
      String queueJson = firstString(store, "queues");
      String batchJson = firstString(store, "batches");
      String cashflowJson = firstString(store, "cashflows");
      Map<String, Object> entry = StrictJson.parseObject(firstString(store, "settlement_entries"));
      String commandJson = stringValue(entry, "command");
      String appliedResultJson = stringValue(entry, "result");
      Map<String, Object> command = StrictJson.parseObject(commandJson);
      Map<String, Object> record = StrictJson.parseObject(priceRecordJson);
      Map<String, Object> deferredRecord = StrictJson.parseObject(deferredPriceRecordJson);
      Map<String, Object> plan = StrictJson.parseObject(planJson);
      Map<String, Object> quote = StrictJson.parseObject(quoteJson);
      Map<String, Object> cashflow = StrictJson.parseObject(cashflowJson);
      Map<String, Object> batch = StrictJson.parseObject(batchJson);
      String ledgerTransactionJson = stringValue(cashflow, "ledger_transaction");
      String ledgerTransactionWire = ledgerTransactionWireJson(ledgerTransactionJson);
      return new FixtureV1(
          storeSnapshotJson,
          eventSnapshotJson,
          stringValue(eventSnapshot, "state_hash"),
          stringValue(store, "state_hash"),
          quoteJson,
          priceRecordJson,
          deferredPriceRecordJson,
          planJson,
          queueJson,
          batchJson,
          cashflowJson,
          commandJson,
          appliedResultJson,
          stringValue(command, "idempotency_key"),
          stringValue(command, "company_id"),
          stringValue(command, "expected_company_state_hash"),
          stringValue(record, "record_id"),
          stringValue(record, "record_hash"),
          stringValue(deferredRecord, "record_id"),
          stringValue(deferredRecord, "record_hash"),
          stringValue(plan, "plan_id"),
          stringValue(plan, "plan_hash"),
          stringValue(quote, "quote_id"),
          stringValue(quote, "quote_hash"),
          stringValue(cashflow, "cashflow_payload_hash"),
          stringValue(batch, "ledger_transaction_id"),
          ledgerTransactionWire);
    }

    /** 将冻结的 snake_case 账本交易夹具映射为 Rust ABI 的 camelCase typed 对象，供假传输严格验证。 */
    private static String ledgerTransactionWireJson(String source) {
      Map<String, Object> legacy = StrictJson.parseObject(source);
      Map<String, Object> wire = new LinkedHashMap<String, Object>();
      wire.put("transactionId", legacy.get("transaction_id"));
      wire.put("accountId", legacy.get("account_id"));
      wire.put("idempotencyKey", legacy.get("idempotency_key"));
      wire.put("tick", legacy.get("tick"));
      wire.put("kind", legacy.get("kind"));
      wire.put("status", legacy.get("status"));
      wire.put("sourceEventId", legacy.get("source_event_id"));
      wire.put("sourceBusinessKey", legacy.get("source_business_key"));
      wire.put("terminationBatchIdentityHash", legacy.get("termination_batch_identity_hash"));
      wire.put("settlementCashflowVersion", legacy.get("settlement_cashflow_version"));
      List<?> legacyPostings = (List<?>) legacy.get("postings");
      if (legacyPostings == null) {
        throw new IllegalStateException("ledger transaction fixture postings are missing");
      }
      List<Map<String, Object>> postings =
          new ArrayList<Map<String, Object>>(legacyPostings.size());
      for (Object rawPosting : legacyPostings) {
        if (!(rawPosting instanceof Map)) {
          throw new IllegalStateException("ledger transaction fixture posting is not an object");
        }
        Map<?, ?> posting = (Map<?, ?>) rawPosting;
        Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put("accountCode", posting.get("account_code"));
        item.put("debitMinorUnits", posting.get("debit_minor_units"));
        item.put("creditMinorUnits", posting.get("credit_minor_units"));
        item.put("instrumentId", posting.get("instrument_id"));
        item.put("quantityUnits", posting.get("quantity_units"));
        item.put("terminationBatchIdentityHash", posting.get("termination_batch_identity_hash"));
        item.put("settlementCashflowVersion", posting.get("settlement_cashflow_version"));
        item.put("memoKey", posting.get("memo_key"));
        postings.add(item);
      }
      wire.put("postings", postings);
      return LiveRuntimeJsonWriteV1.write(wire);
    }

    private static String firstString(Map<String, Object> value, String field) {
      Object items = value.get(field);
      if (!(items instanceof List)) {
        throw new IllegalStateException(field + " is not a list");
      }
      List<?> list = (List<?>) items;
      if (list.isEmpty() || !(list.get(0) instanceof String)) {
        throw new IllegalStateException(field + " has no first string");
      }
      return (String) list.get(0);
    }

    private static String stringValue(Map<String, Object> value, String field) {
      Object item = value.get(field);
      if (!(item instanceof String)) {
        throw new IllegalStateException(field + " is not a string");
      }
      return (String) item;
    }
  }

  private static final class TransportScript implements InvocationHandler {
    private String initializeResponse =
        envelope("INITIALIZED", 41L, 0L, CURRENT_HASH, "null", "null", "null");
    private String terminationResponse;
    private String stateResponse;
    private String terminationRequest;
    private String stateRequest;
    private boolean failTermination;
    private int terminationCalls;
    private int stateCalls;

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      String name = method.getName();
      if ("toString".equals(name)) {
        return "TerminationContractTransport";
      }
      if ("hashCode".equals(name)) {
        return Integer.valueOf(System.identityHashCode(proxy));
      }
      if ("equals".equals(name)) {
        return Boolean.valueOf(proxy == args[0]);
      }
      if ("initialize".equals(name)) {
        return initializeResponse;
      }
      if ("terminationCommand".equals(name)) {
        terminationCalls++;
        terminationRequest = (String) args[1];
        if (failTermination) {
          throw new IllegalStateException("transport failed");
        }
        return required(terminationResponse, name);
      }
      if ("readTerminationState".equals(name)) {
        stateCalls++;
        stateRequest = (String) args[1];
        return required(stateResponse, name);
      }
      throw new UnsupportedOperationException(name + " is not configured");
    }

    private static String required(String response, String operation) {
      if (response == null) {
        throw new UnsupportedOperationException(operation + " is not configured");
      }
      return response;
    }
  }
}
