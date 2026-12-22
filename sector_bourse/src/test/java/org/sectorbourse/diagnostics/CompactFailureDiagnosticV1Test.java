/*
 * 测试职责：验证失败摘要入口只投影异常类型链并返回原生文本与指纹。
 * 失败不变量：不得读取异常消息或堆栈；循环类型链必须显式编码；损坏指纹和协议失败立即拒绝。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CompactFailureDiagnosticV1Test {
  private static final String RESOLVED_FAILURE =
      "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"command\":null,"
          + "\"text\":\"SXB1|E=TEST|C=CTX|X=RE|D=0\",\"fingerprint\":\"1234abcd\","
          + "\"diagnosticCode\":null,\"errorMessage\":null}";

  @Test
  void projectsExceptionTypesWithoutReadingMessagesOrStackTraces() {
    AtomicReference<String> request = new AtomicReference<String>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          return RESOLVED_FAILURE;
        });
    RuntimeException failure = new IllegalStateException();
    failure.initCause(new MessagePoisoningException());

    assertEquals(
        "SXB1|E=TEST|C=CTX|X=RE|D=0",
        CompactFailureDiagnosticV1.format("sxb save runtime", "before save", failure));
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"FORMAT_FAILURE\",\"code\":\"sxb save runtime\","
            + "\"context\":\"before save\",\"failure\":{\"types\":["
            + "\"java.lang.IllegalStateException\","
            + "\"org.sectorbourse.diagnostics.CompactFailureDiagnosticV1Test$MessagePoisoningException\""
            + "],\"cycleStart\":null}}",
        request.get());
    assertFalse(request.get().contains("secret"));
    assertEquals(
        "1234abcd",
        CompactFailureDiagnosticV1.fingerprint("sxb save runtime", "before save", failure));
  }

  @Test
  void encodesNullSelfCycleAndMutualCycleAsTypeGraph() {
    AtomicReference<String> request = new AtomicReference<String>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          return RESOLVED_FAILURE;
        });

    CompactFailureDiagnosticV1.format(null, null, null);
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"FORMAT_FAILURE\",\"code\":null,"
            + "\"context\":null,\"failure\":null}",
        request.get());

    CyclicThrowable self = new CyclicThrowable();
    self.next = self;
    CompactFailureDiagnosticV1.format("SELF", "loop", self);
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"FORMAT_FAILURE\",\"code\":\"SELF\","
            + "\"context\":\"loop\",\"failure\":{\"types\":["
            + "\"org.sectorbourse.diagnostics.CompactFailureDiagnosticV1Test$CyclicThrowable\""
            + "],\"cycleStart\":null}}",
        request.get());

    CyclicThrowable first = new CyclicThrowable();
    CyclicThrowable second = new CyclicThrowable();
    first.next = second;
    second.next = first;
    CompactFailureDiagnosticV1.format("CYCLE", "loop", first);
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"FORMAT_FAILURE\",\"code\":\"CYCLE\","
            + "\"context\":\"loop\",\"failure\":{\"types\":["
            + "\"org.sectorbourse.diagnostics.CompactFailureDiagnosticV1Test$CyclicThrowable\","
            + "\"org.sectorbourse.diagnostics.CompactFailureDiagnosticV1Test$CyclicThrowable\""
            + "],\"cycleStart\":0}}",
        request.get());
  }

  @Test
  void stopsAfterFiveNodesAndFourCauseReadsForLongChains() {
    AtomicInteger causeReads = new AtomicInteger();
    CountingChainThrowable failure = new CountingChainThrowable(causeReads, null);
    for (int index = 0; index < 20; index++) {
      failure = new CountingChainThrowable(causeReads, failure);
    }
    final CountingChainThrowable head = failure;
    AtomicReference<String> request = new AtomicReference<String>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          return RESOLVED_FAILURE;
        });

    assertEquals(
        "SXB1|E=TEST|C=CTX|X=RE|D=0",
        CompactFailureDiagnosticV1.format("LONG", "chain", head));
    assertEquals(4, causeReads.get());
    String type =
        "\"org.sectorbourse.diagnostics.CompactFailureDiagnosticV1Test$CountingChainThrowable\"";
    assertEquals(
        "{\"schemaVersion\":1,\"operation\":\"FORMAT_FAILURE\",\"code\":\"LONG\","
            + "\"context\":\"chain\",\"failure\":{\"types\":["
            + type
            + ","
            + type
            + ","
            + type
            + ","
            + type
            + ","
            + type
            + "],\"cycleStart\":null}}",
        request.get());
  }

  @Test
  void rejectsNoncanonicalFingerprintAndInvalidNativeShapes() {
    String[] malformed = {
      RESOLVED_FAILURE.replace("1234abcd", "1234ABCD"),
      RESOLVED_FAILURE.replace("1234abcd", "1234abc"),
      RESOLVED_FAILURE.replace("\"text\":\"SXB1|E=TEST|C=CTX|X=RE|D=0\"", "\"text\":null"),
      RESOLVED_FAILURE.replace("\"status\":\"RESOLVED\"", "\"status\":\"FUTURE\""),
      "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"command\":null,\"text\":null,"
          + "\"fingerprint\":null,\"diagnosticCode\":\"SXB-DIAGNOSTIC-REQUEST\","
          + "\"errorMessage\":null}"
    };
    for (String response : malformed) {
      DiagnosticCommandV1.bindNativeTransport(value -> response);
      assertThrows(
          IllegalStateException.class,
          () -> CompactFailureDiagnosticV1.format("CODE", "CTX", null),
          response);
    }
    DiagnosticCommandV1.bindNativeTransport(value -> RESOLVED_FAILURE);
    assertTrue(CompactFailureDiagnosticV1.fingerprint("CODE", "CTX", null).matches("[0-9a-f]{8}"));
  }

  private static final class MessagePoisoningException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    @Override
    public String getMessage() {
      throw new AssertionError("exception message must not be read");
    }

    @Override
    public String getLocalizedMessage() {
      throw new AssertionError("localized exception message must not be read");
    }

    @Override
    public String toString() {
      throw new AssertionError("exception toString must not be read");
    }
  }

  private static final class CyclicThrowable extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private Throwable next;

    @Override
    public synchronized Throwable getCause() {
      return next;
    }
  }

  private static final class CountingChainThrowable extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final AtomicInteger causeReads;
    private final Throwable next;

    private CountingChainThrowable(AtomicInteger causeReads, Throwable next) {
      this.causeReads = causeReads;
      this.next = next;
    }

    @Override
    public synchronized Throwable getCause() {
      causeReads.incrementAndGet();
      return next;
    }
  }
}
