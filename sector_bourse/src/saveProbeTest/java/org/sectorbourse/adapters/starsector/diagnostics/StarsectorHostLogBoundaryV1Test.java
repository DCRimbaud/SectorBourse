/*
 * 职责：验证宿主 Log4j 抛出运行时异常或断言错误时，诊断薄边界隔离失败并累计会话失败计数。
 * 边界：作为 saveProbeTest 定向测试只注入纯内存抛错日志器，不访问 Global、游戏日志文件、存档或原生 DLL。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.apache.log4j.Logger;
import org.junit.jupiter.api.Test;

class StarsectorHostLogBoundaryV1Test {
  @Test
  void faultingHostLoggerIsIsolatedAndCounted() {
    StarsectorCampaignDiagnosticsV1 diagnostics = new StarsectorCampaignDiagnosticsV1(true, true);
    FailingLogger logger = new FailingLogger();

    StarsectorHostLogBoundaryV1.warn(
        logger, "[SXB][DIAG] failing host logger", new IllegalStateException("boom"), diagnostics);
    StarsectorHostLogBoundaryV1.info(logger, "[SXB][DEV] failing host logger", null, diagnostics);
    StarsectorHostLogBoundaryV1.debug(
        logger, "[SXB][PERF] failing host logger", new AssertionError("boom"), diagnostics);
    StarsectorHostLogBoundaryV1.error(
        logger, "[SXB][ERROR] failing host logger", new IllegalStateException("boom"), diagnostics);

    assertEquals(4L, diagnostics.hostLogFailureCount());
    diagnostics.close();
    assertEquals(0L, diagnostics.hostLogFailureCount());
  }

  private static final class FailingLogger extends Logger {
    FailingLogger() {
      super("sxb-host-log-test");
    }

    @Override
    public void warn(Object message) {
      throw new IllegalStateException("host warn failure");
    }

    @Override
    public void warn(Object message, Throwable throwable) {
      throw new AssertionError("host warn failure", throwable);
    }

    @Override
    public void info(Object message) {
      throw new AssertionError("host info failure");
    }

    @Override
    public void info(Object message, Throwable throwable) {
      throw new LinkageError("host info failure");
    }

    @Override
    public void error(Object message) {
      throw new IllegalStateException("host error failure");
    }

    @Override
    public void error(Object message, Throwable throwable) {
      throw new AssertionError("host error failure", throwable);
    }

    @Override
    public void debug(Object message, Throwable throwable) {
      throw new IllegalStateException("host debug failure", throwable);
    }
  }
}
