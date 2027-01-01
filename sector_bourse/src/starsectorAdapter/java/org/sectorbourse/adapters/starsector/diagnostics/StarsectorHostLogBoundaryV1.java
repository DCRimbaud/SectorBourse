/*
 * 职责：把 Sector Bourse 诊断写入宿主 Log4j 的调用收进一个薄边界，并吞并宿主日志器异常。
 * 边界：只转发已格式化文本与可选 Throwable，不解析业务载荷、不更改交易/账本状态或重试失败写入。
 * 失败语义：日志器抛出运行时异常、链接错误、断言错误或递归栈溢出时隔离并记录失败计数，不向业务传播。
 * 线程/生命周期：无静态可变状态；调用方传入的日志器与诊断状态各自持有其线程和生命周期契约。
 * 最近修改：2026-12-31。
 */
package org.sectorbourse.adapters.starsector.diagnostics;

import org.apache.log4j.Logger;

/** 宿主日志器的无状态故障隔离边界。 */
public final class StarsectorHostLogBoundaryV1 {
  private StarsectorHostLogBoundaryV1() {}

  static void debug(
      Logger logger,
      String message,
      Throwable failure,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    emit(
        logger,
        diagnostics,
        () -> {
          if (failure == null) {
            logger.debug(message);
          } else {
            logger.debug(message, failure);
          }
        });
  }

  static void info(
      Logger logger,
      String message,
      Throwable failure,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    emit(
        logger,
        diagnostics,
        () -> {
          if (failure == null) {
            logger.info(message);
          } else {
            logger.info(message, failure);
          }
        });
  }

  static void warn(
      Logger logger,
      String message,
      Throwable failure,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    emit(
        logger,
        diagnostics,
        () -> {
          if (failure == null) {
            logger.warn(message);
          } else {
            logger.warn(message, failure);
          }
        });
  }

  static void error(
      Logger logger,
      String message,
      Throwable failure,
      StarsectorCampaignDiagnosticsV1 diagnostics) {
    emit(
        logger,
        diagnostics,
        () -> {
          if (failure == null) {
            logger.error(message);
          } else {
            logger.error(message, failure);
          }
        });
  }

  private static void emit(
      Logger logger, StarsectorCampaignDiagnosticsV1 diagnostics, Runnable invocation) {
    if (logger == null) {
      recordFailure(diagnostics);
      return;
    }
    try {
      invocation.run();
    } catch (Throwable failure) {
      if (failure instanceof ThreadDeath
          || (failure instanceof VirtualMachineError && !(failure instanceof StackOverflowError))) {
        throw (Error) failure;
      }
      recordFailure(diagnostics);
    }
  }

  private static void recordFailure(StarsectorCampaignDiagnosticsV1 diagnostics) {
    if (diagnostics != null) {
      diagnostics.recordHostLogFailure();
    }
  }
}
