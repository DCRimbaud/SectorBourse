/*
 * 测试职责：以脚本化 ABI125 传输和 WalletHostPortV1 验证 Java 组合执行器只调用一次宿主动作、
 * 明确失败不补偿、宿主已变更而 Rust 拒绝时只补偿一次、未知结果不重试且不推进 observation。
 * 边界：不加载 DLL、不访问正式存档或启动游戏。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1.RustWalletShortTransactionExecutorV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletHostPortV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;

class RustWalletShortTransactionAbi125ContractTest {
  private static final String GENERATION = "0000000001";
  private static final String CURRENT_HASH = repeat('a');
  private static final String NEXT_HASH = repeat('1');
  private static final String REQUEST_ID = "sxb-wallet-deposit-25-test";
  private static final String ACCOUNT_ID = "player";
  private static final Money REQUESTED = Money.ofCredits(25L);
  private static final Money OBSERVED = Money.ofCredits(100L);

  @Test
  void successPlanCallsHostOnceAndCommitsRustObservation() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.responses.add(planEnvelope());
    transport.responses.add(appliedEnvelope());
    ScriptedHost host = new ScriptedHost();
    host.results.add(WalletHostPortV1.ApplyResultV1.applied(false));

    WalletShortTransactionResultV1 result =
        executor(transport, host)
            .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID);

    assertEquals(WalletSagaOutcome.COMPLETED, result.outcome());
    assertFalse(result.replayed());
    assertFalse(result.recoveryRequired());
    assertEquals(Money.ofCredits(25L), result.ledgerAppliedAmount());
    assertEquals(1, host.calls.size());
    assertEquals(2, transport.walletCalls);
    assertEquals(1L, transport.client.observation().sequence());
    assertEquals(NEXT_HASH, transport.client.observation().stateHash());
    assertTrue(transport.requests.get(0).contains("\"action\":\"PREPARE\""));
    assertTrue(transport.requests.get(1).contains("\"outcome\":\"CONFIRMED\""));
    assertEquals(Money.ofCredits(100L), host.calls.get(0).before);
    assertEquals(Money.ofCredits(75L), host.calls.get(0).after);
    assertEquals(Money.ofCredits(25L).negated(), host.calls.get(0).delta);
    assertEquals("wallet-idem-v1-test", host.calls.get(0).token);
  }

  @Test
  void explicitHostFailureDoesNotCompensateOrCommit() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.responses.add(planEnvelope());
    transport.responses.add(
        resultEnvelope("FAILED_NO_SIDE_EFFECT", false, false, false, "host-denied"));
    ScriptedHost host = new ScriptedHost();
    host.results.add(WalletHostPortV1.ApplyResultV1.notApplied("host-denied"));

    WalletShortTransactionResultV1 result =
        executor(transport, host)
            .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID);

    assertEquals(WalletSagaOutcome.FAILED_NO_SIDE_EFFECT, result.outcome());
    assertEquals(Money.zero(), result.ledgerAppliedAmount());
    assertFalse(result.recoveryRequired());
    assertEquals(1, host.calls.size());
    assertEquals(2, transport.walletCalls);
    assertEquals(0L, transport.client.observation().sequence());
    assertTrue(transport.requests.get(1).contains("\"outcome\":\"FAILED\""));
  }

  @Test
  void appliedHostEffectRejectedByRustAllowsExactlyOneExplicitCompensation() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.responses.add(planEnvelope());
    transport.responses.add(resultEnvelope("RECOVERY_REQUIRED", false, true, false, "stale-plan"));
    transport.responses.add(compensationEnvelope());
    transport.responses.add(resultEnvelope("RECOVERY_REQUIRED", false, false, true, "stale-plan"));
    ScriptedHost host = new ScriptedHost();
    host.results.add(WalletHostPortV1.ApplyResultV1.applied(false));
    host.results.add(WalletHostPortV1.ApplyResultV1.applied(false));

    WalletShortTransactionResultV1 result =
        executor(transport, host)
            .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID);

    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, result.outcome());
    assertTrue(result.recoveryRequired());
    assertTrue(result.compensationApplied());
    assertFalse(result.compensationAllowed());
    assertEquals(2, host.calls.size());
    assertEquals(4, transport.walletCalls);
    assertEquals(Money.ofCredits(100L), host.calls.get(0).before);
    assertEquals(Money.ofCredits(75L), host.calls.get(0).after);
    assertEquals(Money.ofCredits(25L).negated(), host.calls.get(0).delta);
    assertEquals(Money.ofCredits(75L), host.calls.get(1).before);
    assertEquals(Money.ofCredits(100L), host.calls.get(1).after);
    assertEquals(Money.ofCredits(25L), host.calls.get(1).delta);
    assertEquals("wallet-comp-idem-v1-test", host.calls.get(1).token);
    assertEquals("wallet-comp-v1-test", host.calls.get(1).attemptId);
    assertEquals(0L, transport.client.observation().sequence());
    assertTrue(transport.requests.get(2).contains("\"action\":\"REQUEST_COMPENSATION\""));
    assertTrue(transport.requests.get(3).contains("\"outcome\":\"COMPENSATED\""));
  }

  @Test
  void unknownHostResultStopsWithoutAutomaticCompensationOrRetry() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.responses.add(planEnvelope());
    transport.responses.add(
        resultEnvelope("RECOVERY_REQUIRED", false, false, false, "host-unknown"));
    ScriptedHost host = new ScriptedHost();
    host.results.add(WalletHostPortV1.ApplyResultV1.unknown("host-unknown"));

    WalletShortTransactionResultV1 result =
        executor(transport, host)
            .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID);

    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, result.outcome());
    assertTrue(result.recoveryRequired());
    assertFalse(result.compensationAllowed());
    assertFalse(result.compensationApplied());
    assertEquals(1, host.calls.size());
    assertEquals(2, transport.walletCalls);
    assertEquals(0L, transport.client.observation().sequence());
    assertTrue(transport.requests.get(1).contains("\"outcome\":\"UNKNOWN\""));
  }

  @Test
  void malformedAppliedResultFailsWithoutAdvancingObservation() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.responses.add(planEnvelope());
    transport.responses.add(appliedEnvelopeWithWrongSign());
    ScriptedHost host = new ScriptedHost();
    host.results.add(WalletHostPortV1.ApplyResultV1.applied(false));

    assertThrows(
        LiveRuntimeClientException.class,
        () ->
            executor(transport, host)
                .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID));
    assertEquals(0L, transport.client.observation().sequence());
    assertEquals(CURRENT_HASH, transport.client.observation().stateHash());
  }

  @Test
  void reloadedExecutorUsesSameFrozenBoundsToProveHostReplay() {
    ScriptedTransport firstTransport = new ScriptedTransport();
    firstTransport.responses.add(planEnvelope());
    firstTransport.responses.add(
        resultEnvelope("RECOVERY_REQUIRED", false, false, false, "host-unknown"));
    ScriptedHost firstHost = new ScriptedHost();
    firstHost.results.add(WalletHostPortV1.ApplyResultV1.unknown("host-unknown"));
    executor(firstTransport, firstHost)
        .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID);

    ScriptedTransport reloadedTransport = new ScriptedTransport();
    reloadedTransport.responses.add(planEnvelope());
    reloadedTransport.responses.add(appliedEnvelope());
    ScriptedHost reloadedHost = new ScriptedHost();
    reloadedHost.results.add(WalletHostPortV1.ApplyResultV1.applied(true));
    WalletShortTransactionResultV1 replay =
        executor(reloadedTransport, reloadedHost)
            .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID);

    assertEquals(WalletSagaOutcome.COMPLETED, replay.outcome());
    assertFalse(replay.recoveryRequired());
    assertEquals(1, firstHost.calls.size());
    assertEquals(1, reloadedHost.calls.size());
    assertEquals(firstHost.calls.get(0).before, reloadedHost.calls.get(0).before);
    assertEquals(firstHost.calls.get(0).after, reloadedHost.calls.get(0).after);
    assertEquals(firstHost.calls.get(0).delta, reloadedHost.calls.get(0).delta);
    assertEquals(firstHost.calls.get(0).token, reloadedHost.calls.get(0).token);
  }

  @Test
  void throwingHostIsReportedToRustAsUnknownAndFailsClosed() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.responses.add(planEnvelope());
    transport.responses.add(
        resultEnvelope("RECOVERY_REQUIRED", false, false, false, "wallet-host-exception"));
    ScriptedHost host = new ScriptedHost();
    host.throwNext = true;

    WalletShortTransactionResultV1 result =
        executor(transport, host)
            .execute(WalletShortTransactionModeV1.DEPOSIT, REQUESTED, REQUEST_ID);

    assertEquals(WalletSagaOutcome.RECOVERY_REQUIRED, result.outcome());
    assertTrue(result.recoveryRequired());
    assertEquals(1, host.calls.size());
    assertEquals(2, transport.walletCalls);
    assertTrue(transport.requests.get(1).contains("\"outcome\":\"UNKNOWN\""));
    assertTrue(transport.requests.get(1).contains("wallet-host-exception"));
  }

  private static RustWalletShortTransactionExecutorV1 executor(
      ScriptedTransport transport, ScriptedHost host) {
    RustAuthoritativeCashSessionV1 session =
        RustAuthoritativeCashSessionV1.wrapLiveRuntimeClient(transport.client);
    return new RustWalletShortTransactionExecutorV1(session, host, ACCOUNT_ID);
  }

  private static String planEnvelope() {
    return envelope(
        "PREVIEWED",
        0L,
        CURRENT_HASH,
        "{\"phase\":\"PLAN\",\"plan\":{\"baseGeneration\":\""
            + GENERATION
            + "\",\"baseSequence\":0,\"baseDayId\":1,\"baseTick\":0,\"baseLedgerTick\":0,"
            + "\"baseStateHash\":\""
            + CURRENT_HASH
            + "\",\"requestId\":\""
            + REQUEST_ID
            + "\",\"accountId\":\""
            + ACCOUNT_ID
            + "\",\"mode\":\"DEPOSIT\",\"requestedAmountMinorUnits\":250000,"
            + "\"plannedTransferMinorUnits\":250000,\"walletDeltaMinorUnits\":-250000,"
            + "\"observedWalletBalanceMinorUnits\":1000000,"
            + "\"expectedWalletBalanceAfterMinorUnits\":750000,"
            + "\"mandatoryObligationMinorUnits\":0,\"debtRepaidMinorUnits\":0,"
            + "\"marginLoanRepaidMinorUnits\":0,\"operationId\":\"wallet-op-v1-test\","
            + "\"attemptId\":\"wallet-attempt-v1-test\",\"idempotencyToken\":\"wallet-idem-v1-test\","
            + "\"requestFingerprint\":\"wallet-request-v1-test\"}}");
  }

  private static String appliedEnvelope() {
    return envelope(
        "APPLIED", 1L, NEXT_HASH, resultPhase("COMPLETED", false, false, false, 250000L, null));
  }

  private static String appliedEnvelopeWithWrongSign() {
    return envelope(
        "APPLIED",
        1L,
        NEXT_HASH,
        "{\"phase\":\"RESULT\",\"result\":{\"outcome\":\"COMPLETED\",\"requestId\":\""
            + REQUEST_ID
            + "\",\"accountId\":\""
            + ACCOUNT_ID
            + "\",\"mode\":\"DEPOSIT\",\"requestedAmountMinorUnits\":250000,"
            + "\"plannedTransferMinorUnits\":250000,\"walletDeltaMinorUnits\":250000,"
            + "\"observedWalletBalanceMinorUnits\":1000000,"
            + "\"expectedWalletBalanceAfterMinorUnits\":750000,"
            + "\"ledgerAppliedAmountMinorUnits\":250000,\"mandatoryObligationMinorUnits\":0,"
            + "\"debtRepaidMinorUnits\":0,\"marginLoanRepaidMinorUnits\":0,"
            + "\"cashFreeAfterMinorUnits\":2000000,\"debtAfterMinorUnits\":0,"
            + "\"marginLoanAfterMinorUnits\":0,\"operationId\":\"wallet-op-v1-test\","
            + "\"attemptId\":\"wallet-attempt-v1-test\",\"idempotencyToken\":\"wallet-idem-v1-test\","
            + "\"requestFingerprint\":\"wallet-request-v1-test\",\"replayed\":false,"
            + "\"recoveryRequired\":false,\"compensationAllowed\":false,"
            + "\"compensationApplied\":false,\"diagnosticCode\":null}}}");
  }

  private static String resultEnvelope(
      String outcome,
      boolean replayed,
      boolean compensationAllowed,
      boolean compensationApplied,
      String diagnosticCode) {
    long applied =
        "COMPLETED".equals(outcome) || "PARTIALLY_APPLIED".equals(outcome) ? 250000L : 0L;
    return envelope(
        replayed ? "REPLAYED" : "DEFERRED",
        0L,
        CURRENT_HASH,
        resultPhase(
            outcome, replayed, compensationAllowed, compensationApplied, applied, diagnosticCode));
  }

  private static String resultPhase(
      String outcome,
      boolean replayed,
      boolean compensationAllowed,
      boolean compensationApplied,
      long ledgerApplied,
      String diagnosticCode) {
    return "{\"phase\":\"RESULT\",\"result\":{\"outcome\":\""
        + outcome
        + "\",\"requestId\":\""
        + REQUEST_ID
        + "\",\"accountId\":\""
        + ACCOUNT_ID
        + "\",\"mode\":\"DEPOSIT\",\"requestedAmountMinorUnits\":250000,"
        + "\"plannedTransferMinorUnits\":250000,\"walletDeltaMinorUnits\":-250000,"
        + "\"observedWalletBalanceMinorUnits\":1000000,"
        + "\"expectedWalletBalanceAfterMinorUnits\":750000,"
        + "\"ledgerAppliedAmountMinorUnits\":"
        + ledgerApplied
        + ",\"mandatoryObligationMinorUnits\":0,\"debtRepaidMinorUnits\":0,"
        + "\"marginLoanRepaidMinorUnits\":0,\"cashFreeAfterMinorUnits\":2000000,"
        + "\"debtAfterMinorUnits\":0,\"marginLoanAfterMinorUnits\":0,"
        + "\"operationId\":\"wallet-op-v1-test\",\"attemptId\":\"wallet-attempt-v1-test\","
        + "\"idempotencyToken\":\"wallet-idem-v1-test\","
        + "\"requestFingerprint\":\"wallet-request-v1-test\",\"replayed\":"
        + replayed
        + ",\"recoveryRequired\":"
        + "RECOVERY_REQUIRED".equals(outcome)
        + ",\"compensationAllowed\":"
        + compensationAllowed
        + ",\"compensationApplied\":"
        + compensationApplied
        + ",\"diagnosticCode\":"
        + (diagnosticCode == null ? "null" : "\"" + diagnosticCode + "\"")
        + "}}";
  }

  private static String compensationEnvelope() {
    return envelope(
        "PREVIEWED",
        0L,
        CURRENT_HASH,
        "{\"phase\":\"COMPENSATION\",\"compensation\":{\"accountId\":\"player\","
            + "\"reverseWalletDeltaMinorUnits\":250000,\"operationId\":\"wallet-op-v1-test\","
            + "\"attemptId\":\"wallet-attempt-v1-test\",\"idempotencyToken\":\"wallet-idem-v1-test\","
            + "\"requestFingerprint\":\"wallet-request-v1-test\","
            + "\"compensationId\":\"wallet-comp-v1-test\","
            + "\"compensationToken\":\"wallet-comp-idem-v1-test\"}}");
  }

  private static String envelope(
      String status, long sequence, String stateHash, String resultJson) {
    return "{\"status\":\""
        + status
        + "\",\"diagnosticCode\":null,\"diagnostic\":null,\"handleId\":1,\"sequence\":"
        + sequence
        + ",\"generation\":\""
        + GENERATION
        + "\",\"dayId\":1,\"tick\":0,\"ledgerTick\":0,\"stateHash\":\""
        + stateHash
        + "\",\"result\":"
        + resultJson
        + ",\"snapshotJson\":null}";
  }

  private static String repeat(char value) {
    StringBuilder result = new StringBuilder(64);
    for (int index = 0; index < 64; index++) {
      result.append(value);
    }
    return result.toString();
  }

  private static final class HostCall {
    private final String accountId;
    private final Money before;
    private final Money after;
    private final Money delta;
    private final String token;
    private final String attemptId;

    private HostCall(
        String accountId, Money before, Money after, Money delta, String token, String attemptId) {
      this.accountId = accountId;
      this.before = before;
      this.after = after;
      this.delta = delta;
      this.token = token;
      this.attemptId = attemptId;
    }
  }

  private static final class ScriptedHost implements WalletHostPortV1 {
    private final Deque<ApplyResultV1> results = new ArrayDeque<ApplyResultV1>();
    private final List<HostCall> calls = new ArrayList<HostCall>();
    private boolean throwNext;

    @Override
    public Money observeExactBalance() {
      return OBSERVED;
    }

    @Override
    public ApplyResultV1 applyExactOnce(
        String accountId,
        Money expectedBalanceBefore,
        Money expectedBalanceAfter,
        Money expectedWalletDelta,
        String idempotencyToken,
        String attemptId) {
      calls.add(
          new HostCall(
              accountId,
              expectedBalanceBefore,
              expectedBalanceAfter,
              expectedWalletDelta,
              idempotencyToken,
              attemptId));
      if (throwNext) {
        throwNext = false;
        throw new IllegalStateException("injected wallet host failure");
      }
      ApplyResultV1 result = results.pollFirst();
      if (result == null) {
        throw new AssertionError("unexpected host wallet call");
      }
      return result;
    }
  }

  private static final class ScriptedTransport implements InvocationHandler {
    private final Deque<String> responses = new ArrayDeque<String>();
    private final List<String> requests = new ArrayList<String>();
    private int walletCalls;
    private final LiveRuntimeClientV1 client;

    private ScriptedTransport() {
      LiveRuntimeClientV1.Transport transport =
          (LiveRuntimeClientV1.Transport)
              Proxy.newProxyInstance(
                  LiveRuntimeClientV1.class.getClassLoader(),
                  new Class<?>[] {LiveRuntimeClientV1.Transport.class},
                  this);
      this.client = LiveRuntimeClientV1.initialize("{}", transport);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      String name = method.getName();
      if ("toString".equals(name)) {
        return "WalletAbi125TestTransport";
      }
      if ("hashCode".equals(name)) {
        return Integer.valueOf(System.identityHashCode(proxy));
      }
      if ("equals".equals(name)) {
        return Boolean.valueOf(proxy == args[0]);
      }
      if ("initialize".equals(name)) {
        return envelope("INITIALIZED", 0L, CURRENT_HASH, "null");
      }
      if ("walletShortTransaction".equals(name)) {
        walletCalls++;
        requests.add((String) args[1]);
        String response = responses.pollFirst();
        if (response == null) {
          throw new AssertionError("unexpected wallet ABI call");
        }
        return response;
      }
      throw new UnsupportedOperationException(name + " is not configured");
    }
  }
}
