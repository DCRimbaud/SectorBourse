/*
 * 测试职责：验证日切“明确未提交拒绝”与不可逆失败锁在行为策略和宿主接线层严格分开。
 * 边界：验证纯策略对象并读取宿主适配器源码契约，不加载原生库，也不启动游戏。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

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

  private static String readSource(String relativePath) throws IOException {
    return new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
  }
}
