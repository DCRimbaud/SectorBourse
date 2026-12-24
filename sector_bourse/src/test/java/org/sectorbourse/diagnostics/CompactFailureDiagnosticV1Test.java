/*
 * 测试职责：验证失败摘要入口只投影异常类型链为 typed 请求并返回原生文本与指纹。
 * 失败不变量：不得读取异常消息或堆栈；循环类型链必须显式编码；损坏指纹和协议失败立即拒绝。
 */
package org.sectorbourse.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbDiagnosticReportFailureChainRequestV1T;
import sxb.protocol.SxbDiagnosticReportRequestV1KindV1;
import sxb.protocol.SxbOp140ResolveDiagnosticsRequestV1T;

class CompactFailureDiagnosticV1Test {
  private static final ResponseEnvelopeV1T RESOLVED_FAILURE =
      DiagnosticResponseFixturesV1.resolvedFailure("SXB1|E=TEST|C=CTX|X=RE|D=0", "1234abcd");

  @Test
  void projectsExceptionTypesWithoutReadingMessagesOrStackTraces() {
    AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T> request =
        new AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T>();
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
    SxbOp140ResolveDiagnosticsRequestV1T encoded = request.get();
    assertEquals(SxbDiagnosticReportRequestV1KindV1.FormatFailure, encoded.getTag());
    assertEquals(1L, encoded.getSchemaVersion());
    assertTrue(encoded.getHasCode());
    assertFalse(encoded.getCodeIsNull());
    assertEquals("sxb save runtime", encoded.getCode());
    assertTrue(encoded.getHasContext());
    assertFalse(encoded.getContextIsNull());
    assertEquals("before save", encoded.getContext());
    SxbDiagnosticReportFailureChainRequestV1T graph = encoded.getFailure();
    String[] types = graph.getTypes();
    assertEquals(2, types.length);
    assertEquals("java.lang.IllegalStateException", types[0]);
    assertEquals(MessagePoisoningException.class.getName(), types[1]);
    assertTrue(graph.getCycleStartIsNull());
    assertEquals(0L, graph.getCycleStart());
    assertFalse(encoded.getCode().contains("secret"));
    assertFalse(encoded.getContext().contains("secret"));
    assertEquals(
        "1234abcd",
        CompactFailureDiagnosticV1.fingerprint("sxb save runtime", "before save", failure));
  }

  @Test
  void encodesNullSelfCycleAndMutualCycleAsTypeGraph() {
    AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T> request =
        new AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          return RESOLVED_FAILURE;
        });

    CompactFailureDiagnosticV1.format(null, null, null);
    SxbOp140ResolveDiagnosticsRequestV1T encoded = request.get();
    assertTrue(encoded.getHasCode());
    assertTrue(encoded.getCodeIsNull());
    assertTrue(encoded.getHasContext());
    assertTrue(encoded.getContextIsNull());
    assertTrue(encoded.getHasFailure());
    assertTrue(encoded.getFailureIsNull());
    assertNull(encoded.getFailure());

    CyclicThrowable self = new CyclicThrowable();
    self.next = self;
    CompactFailureDiagnosticV1.format("SELF", "loop", self);
    encoded = request.get();
    assertEquals("SELF", encoded.getCode());
    assertEquals("loop", encoded.getContext());
    graphAssertSingleType(encoded.getFailure(), CyclicThrowable.class.getName());

    CyclicThrowable first = new CyclicThrowable();
    CyclicThrowable second = new CyclicThrowable();
    first.next = second;
    second.next = first;
    CompactFailureDiagnosticV1.format("CYCLE", "loop", first);
    encoded = request.get();
    String[] types = encoded.getFailure().getTypes();
    assertEquals(2, types.length);
    assertEquals(CyclicThrowable.class.getName(), types[0]);
    assertEquals(CyclicThrowable.class.getName(), types[1]);
    assertFalse(encoded.getFailure().getCycleStartIsNull());
    assertEquals(0, encoded.getFailure().getCycleStart());
  }

  @Test
  void stopsAfterFiveNodesAndFourCauseReadsForLongChains() {
    AtomicInteger causeReads = new AtomicInteger();
    CountingChainThrowable failure = new CountingChainThrowable(causeReads, null);
    for (int index = 0; index < 20; index++) {
      failure = new CountingChainThrowable(causeReads, failure);
    }
    final CountingChainThrowable head = failure;
    AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T> request =
        new AtomicReference<SxbOp140ResolveDiagnosticsRequestV1T>();
    DiagnosticCommandV1.bindNativeTransport(
        value -> {
          request.set(value);
          return RESOLVED_FAILURE;
        });

    assertEquals(
        "SXB1|E=TEST|C=CTX|X=RE|D=0", CompactFailureDiagnosticV1.format("LONG", "chain", head));
    assertEquals(4, causeReads.get());
    String[] types = request.get().getFailure().getTypes();
    assertEquals(5, types.length);
    for (String type : types) {
      assertEquals(CountingChainThrowable.class.getName(), type);
    }
    assertTrue(request.get().getFailure().getCycleStartIsNull());
  }

  @Test
  void rejectsNoncanonicalFingerprintAndInvalidTypedShapes() {
    ResponseEnvelopeV1T[] malformed = {
      DiagnosticResponseFixturesV1.resolvedFailure("text", "1234ABCD"),
      DiagnosticResponseFixturesV1.resolvedFailure("text", "1234abc"),
      DiagnosticResponseFixturesV1.resolvedFailure(null, "1234abcd"),
      DiagnosticResponseFixturesV1.response(
          LiveStatus.ERROR, null, "text", "1234abcd", "SXB-X", null),
      DiagnosticResponseFixturesV1.invalidInput("SXB-DIAGNOSTIC-REQUEST")
    };
    for (ResponseEnvelopeV1T response : malformed) {
      DiagnosticCommandV1.bindNativeTransport(value -> response);
      assertThrows(
          IllegalStateException.class,
          () -> CompactFailureDiagnosticV1.format("CODE", "CTX", null));
    }
    DiagnosticCommandV1.bindNativeTransport(value -> RESOLVED_FAILURE);
    assertTrue(CompactFailureDiagnosticV1.fingerprint("CODE", "CTX", null).matches("[0-9a-f]{8}"));
  }

  private static void graphAssertSingleType(
      SxbDiagnosticReportFailureChainRequestV1T graph, String expected) {
    assertEquals(1, graph.getTypes().length);
    assertEquals(expected, graph.getTypes()[0]);
    assertTrue(graph.getCycleStartIsNull());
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
