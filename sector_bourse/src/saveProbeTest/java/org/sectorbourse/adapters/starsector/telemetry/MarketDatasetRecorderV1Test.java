/*
 * 测试职责：验证 ABI158 录制器的薄宿主边界、路径来源、开关、生命周期门控和失败隔离。
 * 边界：使用注入的 typed 传输与路径源，不加载 DLL、不访问游戏 Global、不写真实数据集。
 */
package org.sectorbourse.adapters.starsector.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp158RecordMarketDatasetRequestV1T;
import sxb.protocol.SxbOp158RecordMarketDatasetResultV1T;

class MarketDatasetRecorderV1Test {
  @Test
  void recordingDisabledSkipsPathAndTransport() {
    ScriptedTransport transport = new ScriptedTransport();
    CountingPathSource pathSource = new CountingPathSource("C:\\saves\\common");
    CountingReporter reporter = new CountingReporter();
    MarketDatasetRecorderV1 recorder = new MarketDatasetRecorderV1(transport, pathSource, reporter);

    assertFalse(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            false,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertFalse(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            false,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_FLUSH));
    assertEquals(0, pathSource.calls);
    assertEquals(0, transport.calls);
    assertEquals(0, reporter.warnings);
  }

  @Test
  void queuesThroughAbi158WithExactSaveScopeRootAndCommittedFence() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.response = response(LiveStatus.PROJECTED, result("QUEUED", false, 2L, false));
    CountingPathSource pathSource = new CountingPathSource("C:\\saves\\common");
    CountingReporter reporter = new CountingReporter();
    MarketDatasetRecorderV1 recorder = new MarketDatasetRecorderV1(transport, pathSource, reporter);

    assertTrue(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertEquals(1, pathSource.calls);
    assertEquals(1, transport.calls);
    assertEquals(9L, transport.lastHandleId);
    SxbOp158RecordMarketDatasetRequestV1T request = transport.lastRequest;
    assertEquals(1L, request.getSchemaVersion());
    assertEquals("C:\\saves\\common", request.getCommonRoot());
    assertEquals("0000000007", request.getExpectedGeneration());
    assertEquals(11L, request.getExpectedSequence());
    assertEquals(4L, request.getExpectedDayId());
    assertEquals(2L, request.getExpectedTick());
    assertTrue(request.getDeveloperMode());
    assertEquals(MarketDatasetRecorderV1.ACTION_ENQUEUE, request.getDatasetAction());
    assertEquals(0, reporter.warnings);
  }

  @Test
  void closedSessionOrLateAuthorityCallbackNeverCallsTransport() {
    ScriptedTransport transport = new ScriptedTransport();
    CountingPathSource pathSource = new CountingPathSource("C:\\saves\\common");
    CountingReporter reporter = new CountingReporter();
    MarketDatasetRecorderV1 recorder = new MarketDatasetRecorderV1(transport, pathSource, reporter);

    assertFalse(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            false,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertFalse(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            false,
            MarketDatasetRecorderV1.ACTION_FLUSH));
    assertEquals(0, pathSource.calls);
    assertEquals(0, transport.calls);
  }

  @Test
  void writeFailureIsContainedAndEveryFailedAttemptReports() {
    AtomicInteger attempts = new AtomicInteger();
    ScriptedTransport transport =
        new ScriptedTransport() {
          @Override
          public ResponseEnvelopeV1T invoke(
              long handleId, SxbOp158RecordMarketDatasetRequestV1T request) {
            attempts.incrementAndGet();
            if (attempts.get() == 1 || attempts.get() == 2 || attempts.get() == 4) {
              throw new IllegalStateException("simulated dataset failure");
            }
            return response(LiveStatus.PROJECTED, result("QUEUED", false, 2L, false));
          }
        };
    CountingReporter reporter = new CountingReporter();
    MarketDatasetRecorderV1 recorder =
        new MarketDatasetRecorderV1(
            transport, new CountingPathSource("C:\\saves\\common"), reporter);

    assertFalse(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertFalse(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertEquals(2, reporter.warnings);
    assertTrue(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertFalse(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertEquals(3, reporter.warnings);
    assertEquals(4, attempts.get());
  }

  @Test
  void newRecorderSessionStillReportsItsFirstFailure() {
    CountingReporter firstReporter = new CountingReporter();
    CountingReporter secondReporter = new CountingReporter();
    MarketDatasetRecorderV1 first =
        new MarketDatasetRecorderV1(
            (handleId, request) -> {
              throw new IllegalStateException("first session failure");
            },
            new CountingPathSource("C:\\saves\\common"),
            firstReporter);
    MarketDatasetRecorderV1 second =
        new MarketDatasetRecorderV1(
            (handleId, request) -> {
              throw new IllegalStateException("second session failure");
            },
            new CountingPathSource("C:\\saves\\common"),
            secondReporter);

    assertFalse(
        first.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertFalse(
        second.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            true,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_ENQUEUE));
    assertEquals(1, firstReporter.warnings);
    assertEquals(1, secondReporter.warnings);
  }

  @Test
  void saveFlushAndDisabledDiscardCarryExactActionAndDeveloperFlag() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.response = response(LiveStatus.PROJECTED, result("FLUSHED", false, 2L, true));
    CountingPathSource pathSource = new CountingPathSource("C:\\saves\\common");
    CountingReporter reporter = new CountingReporter();
    MarketDatasetRecorderV1 recorder = new MarketDatasetRecorderV1(transport, pathSource, reporter);

    assertTrue(
        recorder.invoke(
            9L, "0000000007", 11L, 4L, 2L, true, true, true, MarketDatasetRecorderV1.ACTION_FLUSH));
    assertEquals(MarketDatasetRecorderV1.ACTION_FLUSH, transport.lastRequest.getDatasetAction());
    assertTrue(transport.lastRequest.getDeveloperMode());

    transport.response = response(LiveStatus.PROJECTED, result("DISCARDED", false, 0L, false));
    assertTrue(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            false,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_DISCARD));
    assertEquals(MarketDatasetRecorderV1.ACTION_DISCARD, transport.lastRequest.getDatasetAction());
    assertFalse(transport.lastRequest.getDeveloperMode());
    assertEquals(2, transport.calls);
  }

  @Test
  void disabledDiscardDoesNotRequireResolvableCommonRoot() {
    ScriptedTransport transport = new ScriptedTransport();
    transport.response = response(LiveStatus.PROJECTED, result("DISCARDED", false, 0L, false));
    CountingPathSource pathSource = new CountingPathSource(null);
    CountingReporter reporter = new CountingReporter();
    MarketDatasetRecorderV1 recorder = new MarketDatasetRecorderV1(transport, pathSource, reporter);

    assertTrue(
        recorder.invoke(
            9L,
            "0000000007",
            11L,
            4L,
            2L,
            false,
            true,
            true,
            MarketDatasetRecorderV1.ACTION_DISCARD));
    assertEquals("", transport.lastRequest.getCommonRoot());
    assertEquals(0, pathSource.calls);
    assertEquals(0, reporter.warnings);
  }

  @Test
  void scopeRootUsesSharedTrainingArchiveInsteadOfOneSaveSlot() {
    Optional<String> root =
        StarsectorSaveMarketDatasetDirectoryV1.scopeRootFor("C:\\saves", "ds-0123456789abcdef");
    assertTrue(root.isPresent());
    Path path = Paths.get(root.get());
    assertTrue(path.isAbsolute());
    assertTrue(path.endsWith(Paths.get("sector_bourse_training", "ds-0123456789abcdef")));
    assertFalse(path.toString().contains("save_Rimbaud_42"));
    assertFalse(
        StarsectorSaveMarketDatasetDirectoryV1.scopeRootFor("C:\\saves", "..\\other-scope")
            .isPresent());
    assertFalse(StarsectorSaveMarketDatasetDirectoryV1.scopeRootFor("C:\\saves", "..").isPresent());
  }

  @Test
  void datasetConstantsKeepNamespacedOutputLayout() {
    assertEquals("market-dataset-v1", MarketDatasetRecorderV1.ROOT_PATH);
    assertEquals("market-dataset-v1", MarketDatasetRecorderV1.DATASET_ID);
    assertEquals(
        "company-disruption-observation-v1", MarketDatasetRecorderV1.COMPANY_DISRUPTION_ROOT_PATH);
    assertEquals(
        "company-disruption-observation-v1", MarketDatasetRecorderV1.COMPANY_DISRUPTION_DATASET_ID);
  }

  private static SxbOp158RecordMarketDatasetResultV1T result(
      String outcome, boolean alreadyRecorded, long records, boolean manifestWritten) {
    SxbOp158RecordMarketDatasetResultV1T result = new SxbOp158RecordMarketDatasetResultV1T();
    result.setSchemaVersion(1L);
    result.setOutcome(outcome);
    result.setAlreadyRecorded(alreadyRecorded);
    result.setDatasetRoot(
        "C:\\saves\\sector_bourse_training\\ds-test\\" + MarketDatasetRecorderV1.ROOT_PATH);
    result.setManifestPath(result.getDatasetRoot() + "\\dataset.json");
    result.setObservationPath(result.getDatasetRoot() + "\\observations-0000000007-4-2.json");
    result.setGenerationId("0000000007");
    result.setDayId(4L);
    result.setTick(2L);
    result.setRecordCount(records);
    result.setObservationBytes(512L);
    result.setManifestWritten(manifestWritten);
    return result;
  }

  private static ResponseEnvelopeV1T response(
      int status, SxbOp158RecordMarketDatasetResultV1T result) {
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.RECORD_MARKET_DATASET, status, null, result);
  }

  private static final class CountingPathSource
      implements MarketDatasetRecorderV1.DatasetRootSource {
    private final String root;
    int calls;

    CountingPathSource(String root) {
      this.root = root;
    }

    @Override
    public Optional<String> resolve() {
      calls++;
      return Optional.ofNullable(root);
    }
  }

  private static final class CountingReporter implements MarketDatasetRecorderV1.Reporter {
    int warnings;

    @Override
    public void developer(String message) {}

    @Override
    public void warn(String code, Throwable failure) {
      warnings++;
    }
  }

  private static class ScriptedTransport implements MarketDatasetRecorderV1.Transport {
    ResponseEnvelopeV1T response;
    int calls;
    long lastHandleId;
    SxbOp158RecordMarketDatasetRequestV1T lastRequest = null;

    @Override
    public ResponseEnvelopeV1T invoke(
        long handleId, SxbOp158RecordMarketDatasetRequestV1T request) {
      calls++;
      lastHandleId = handleId;
      lastRequest = request;
      return response;
    }
  }
}
