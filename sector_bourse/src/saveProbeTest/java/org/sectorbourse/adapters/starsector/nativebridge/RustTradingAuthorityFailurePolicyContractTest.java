/*
 * 测试职责：验证日切“明确未提交拒绝”与不可逆失败锁在行为策略和宿主接线层严格分开。
 * 边界：验证纯策略对象并读取宿主适配器源码契约，不加载原生库，也不启动游戏。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.CashTradingObservationV1;

class RustTradingAuthorityFailurePolicyContractTest {
  @Test
  void committedBoundaryRejectionRemainsRetryableWithoutPoisoningRuntime() {
    // 行为不变量：只有 Rust 已验证 committed observation 未变化的拒绝允许重试；普通运行时
    // 异常或传输/协议失败仍必须锁住 authority。包装异常沿 cause 链识别，避免上层重新包装
    // 后丢失“明确未提交”的语义。
    IllegalStateException rejected =
        new RustTradingAuthorityV1.MarketAdvanceRejectedException("rejected");
    assertTrue(RustTradingAuthorityV1.isRetryableMarketAdvanceFailure(rejected));
    assertFalse(RustTradingAuthorityV1.shouldLockRuntimeAfterAdvanceFailure(rejected));

    RuntimeException wrapped = new IllegalStateException("wrapped", rejected);
    assertTrue(RustTradingAuthorityV1.isRetryableMarketAdvanceFailure(wrapped));
    assertFalse(RustTradingAuthorityV1.shouldLockRuntimeAfterAdvanceFailure(wrapped));

    IllegalStateException uncertain = new IllegalStateException("transport failed");
    assertFalse(RustTradingAuthorityV1.isRetryableMarketAdvanceFailure(uncertain));
    assertTrue(RustTradingAuthorityV1.shouldLockRuntimeAfterAdvanceFailure(uncertain));
  }

  @Test
  void hostClockBridgeKeepsAuthorityAliveForRetryableRejection() throws IOException {
    // 接线不变量：authority 自身不能加锁还不够，UI 时钟桥与内部 executeMarketAdvance 也必须
    // 先识别可重试拒绝，不能在调用层直接关闭会话或写入 markFailed。这里同时锁定两条宿主
    // 边界，防止后续重构把行为策略重新绕过。
    String authoritySource =
        readSource(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/RustTradingAuthorityV1.java");
    int executeStart =
        authoritySource.indexOf(
            "private LiveRuntimeDomainAdapterV1.AdvanceMarketSessionResultV1 executeMarketAdvance(");
    int catchStart =
        authoritySource.indexOf("} catch (RuntimeException | LinkageError failure)", executeStart);
    int finallyStart = authoritySource.indexOf("} finally {", catchStart);
    assertTrue(executeStart > 0);
    assertTrue(catchStart > executeStart);
    assertTrue(finallyStart > catchStart);
    String executeCatch = authoritySource.substring(catchStart, finallyStart);
    assertTrue(executeCatch.contains("isRetryableMarketAdvanceFailure(failure)"));
    assertTrue(
        executeCatch.indexOf("isRetryableMarketAdvanceFailure(failure)")
            < executeCatch.indexOf("markFailed("));
    int commitFence =
        authoritySource.indexOf(
            "requireMarketAdvanceCommitFence(observation, cashSession.observation())",
            executeStart);
    assertTrue(commitFence > executeStart && commitFence < catchStart);
    assertTrue(
        authoritySource
            .substring(commitFence, catchStart)
            .contains("request.setExpectedSequence(commitFence.sequence())"));
    String dayOpenSource =
        readSource(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketDayOpenSource.java");
    assertTrue(dayOpenSource.contains("SectorBourseDiagnosticLog.developerFor("));
    assertTrue(dayOpenSource.contains("StarsectorCampaignDiagnosticsV1 diagnostics"));
    String companyObserver =
        readSource(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorCompanyLifecycleObserver.java");
    assertTrue(companyObserver.contains("SectorBourseDiagnosticLog.developerFor("));
    assertTrue(companyObserver.contains("StarsectorCampaignDiagnosticsV1 diagnostics"));

    String pluginSource =
        readSource(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/SectorBourseModPlugin.java");
    int uiMethodStart =
        pluginSource.indexOf("public static synchronized boolean advanceMarketClockForUi(");
    int uiMethodEnd =
        pluginSource.indexOf(
            "public static synchronized boolean ensureMarketClockAlignedForUi(", uiMethodStart);
    assertTrue(uiMethodStart > 0);
    assertTrue(uiMethodEnd > uiMethodStart);
    String uiMethod = pluginSource.substring(uiMethodStart, uiMethodEnd);
    int retryBranch = uiMethod.indexOf("isRetryableMarketAdvanceFailure(failure)");
    int disableCall = uiMethod.indexOf("disableRustTradingAuthorityFor(authority)");
    assertTrue(retryBranch > 0);
    assertTrue(disableCall > retryBranch);
    assertTrue(uiMethod.substring(retryBranch, disableCall).contains("return false;"));
  }

  @Test
  void marketAdvanceCommitFenceAcceptsPreparationSequenceAdvanceButRejectsClockChanges() {
    GenerationId generation = new GenerationId("0000000001");
    CashTradingObservationV1 prepared =
        new CashTradingObservationV1(generation, 1L, 100L, 3L, 3L, repeat('a'));
    CashTradingObservationV1 advancedSequence =
        new CashTradingObservationV1(generation, 2L, 100L, 3L, 3L, repeat('b'));
    assertSame(
        advancedSequence,
        RustTradingAuthorityV1.requireMarketAdvanceCommitFence(prepared, advancedSequence));

    CashTradingObservationV1 changedDay =
        new CashTradingObservationV1(generation, 2L, 101L, 3L, 3L, repeat('c'));
    CashTradingObservationV1 changedTick =
        new CashTradingObservationV1(generation, 2L, 100L, 4L, 4L, repeat('d'));
    CashTradingObservationV1 changedGeneration =
        new CashTradingObservationV1(new GenerationId("0000000002"), 2L, 100L, 3L, 3L, repeat('e'));
    assertThrows(
        IllegalStateException.class,
        () -> RustTradingAuthorityV1.requireMarketAdvanceCommitFence(prepared, changedDay));
    assertThrows(
        IllegalStateException.class,
        () -> RustTradingAuthorityV1.requireMarketAdvanceCommitFence(prepared, changedTick));
    assertThrows(
        IllegalStateException.class,
        () -> RustTradingAuthorityV1.requireMarketAdvanceCommitFence(prepared, changedGeneration));
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }

  private static String readSource(String relativePath) throws IOException {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
