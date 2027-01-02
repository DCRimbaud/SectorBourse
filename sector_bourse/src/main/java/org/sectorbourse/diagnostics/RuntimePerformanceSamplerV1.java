/*
 * 职责：以固定容量环形缓冲采样帧间隔、终端渲染、主线程业务、JNI 与持久化分阶段耗时，并汇总 GC 与堆快照。
 * 边界：不读取游戏对象、不写文件、不在采样热路径分配对象；调用方须在同一 owner 线程采样。
 * 失败语义：非法时间值拒绝；无样本时百分位返回 -1，调用方不得把它解释为 0 毫秒。
 */
package org.sectorbourse.diagnostics;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 游戏内运行时性能证据的无依赖采样器。 */
public final class RuntimePerformanceSamplerV1 {
  /** 每类耗时保留的最近样本数。 */
  public static final int CAPACITY = 4096;

  /** 单次 JNI 阶段读取的软预算；超过后仍可继续运行，但应留下性能契约诊断。 */
  public static final long JNI_STAGE_SOFT_BUDGET_NANOS = 2_000_000L;

  /** 单次终端主体绘制的软预算，按 30 FPS 的最短完整帧时计算。 */
  public static final long RENDER_SOFT_BUDGET_NANOS = 33_333_333L;

  private static final int JNI_STAGE_COUNT = RuntimeJniStageV1.values().length;
  private static final int UI_STAGE_COUNT = RuntimeUiStageV1.values().length;
  private static final int PERSISTENCE_STAGE_COUNT = RuntimePersistenceStageV1.values().length;

  private final long[] frameIntervalsNanos = new long[CAPACITY];
  private final long[] renderDurationsNanos = new long[CAPACITY];
  private final long[][] jniStageDurationsNanos = new long[JNI_STAGE_COUNT][CAPACITY];
  private final int[] jniStageCounts = new int[JNI_STAGE_COUNT];
  private final int[] jniStageCursors = new int[JNI_STAGE_COUNT];
  private final long[][] uiStageDurationsNanos = new long[UI_STAGE_COUNT][CAPACITY];
  private final int[] uiStageCounts = new int[UI_STAGE_COUNT];
  private final int[] uiStageCursors = new int[UI_STAGE_COUNT];
  private final long[][] persistenceStageDurationsNanos =
      new long[PERSISTENCE_STAGE_COUNT][CAPACITY];
  private final int[] persistenceStageCounts = new int[PERSISTENCE_STAGE_COUNT];
  private final int[] persistenceStageCursors = new int[PERSISTENCE_STAGE_COUNT];
  private final List<GarbageCollectorMXBean> collectors;
  private int frameCount;
  private int frameCursor;
  private int renderCount;
  private int renderCursor;
  private long lastFrameNanos;
  private long startedNanos;
  private long gcCollectionsAtStart;
  private long gcTimeMillisAtStart;

  public RuntimePerformanceSamplerV1() {
    this.collectors =
        Collections.unmodifiableList(
            new ArrayList<GarbageCollectorMXBean>(ManagementFactory.getGarbageCollectorMXBeans()));
    reset();
  }

  /** 清空样本并重新建立 GC 基线。 */
  public void reset() {
    reset(true);
  }

  /** 开始新的终端对话框会话：清空帧时、渲染和 JNI 样本并重置窗口基线，保留跨会话持久化样本。 */
  public void resetSessionMetrics() {
    reset(false);
  }

  private void reset(boolean clearPersistenceStages) {
    Arrays.fill(frameIntervalsNanos, 0L);
    Arrays.fill(renderDurationsNanos, 0L);
    frameCount = 0;
    frameCursor = 0;
    renderCount = 0;
    renderCursor = 0;
    for (int stageIndex = 0; stageIndex < JNI_STAGE_COUNT; stageIndex++) {
      Arrays.fill(jniStageDurationsNanos[stageIndex], 0L);
      jniStageCounts[stageIndex] = 0;
      jniStageCursors[stageIndex] = 0;
    }
    for (int stageIndex = 0; stageIndex < UI_STAGE_COUNT; stageIndex++) {
      Arrays.fill(uiStageDurationsNanos[stageIndex], 0L);
      uiStageCounts[stageIndex] = 0;
      uiStageCursors[stageIndex] = 0;
    }
    if (clearPersistenceStages) {
      for (int stageIndex = 0; stageIndex < PERSISTENCE_STAGE_COUNT; stageIndex++) {
        Arrays.fill(persistenceStageDurationsNanos[stageIndex], 0L);
        persistenceStageCounts[stageIndex] = 0;
        persistenceStageCursors[stageIndex] = 0;
      }
    }
    lastFrameNanos = 0L;
    startedNanos = System.nanoTime();
    gcCollectionsAtStart = gcCollectionCount();
    gcTimeMillisAtStart = gcCollectionTimeMillis();
  }

  /**
   * 记录一次主线程帧入口时间；首个样本只建立基线，不产生帧间隔。
   *
   * @param nowNanos 单调时钟纳秒时间
   */
  public void recordFrame(long nowNanos) {
    if (nowNanos <= 0L) {
      throw new IllegalArgumentException("nowNanos must be positive");
    }
    if (lastFrameNanos != 0L && nowNanos > lastFrameNanos) {
      frameIntervalsNanos[frameCursor] = nowNanos - lastFrameNanos;
      frameCursor = (frameCursor + 1) % CAPACITY;
      if (frameCount < CAPACITY) {
        frameCount++;
      }
    }
    lastFrameNanos = nowNanos;
  }

  /**
   * 记录一次终端渲染主体耗时。
   *
   * @param durationNanos 非负纳秒耗时
   */
  public void recordRenderDuration(long durationNanos) {
    if (durationNanos < 0L) {
      throw new IllegalArgumentException("durationNanos must be non-negative");
    }
    renderDurationsNanos[renderCursor] = durationNanos;
    renderCursor = (renderCursor + 1) % CAPACITY;
    if (renderCount < CAPACITY) {
      renderCount++;
    }
  }

  /**
   * 记录一次 Rust JNI 读取阶段耗时。
   *
   * @param stage 稳定阶段标识
   * @param durationNanos 非负纳秒耗时
   */
  public void recordJniStage(RuntimeJniStageV1 stage, long durationNanos) {
    if (stage == null) {
      throw new IllegalArgumentException("stage must not be null");
    }
    if (durationNanos < 0L) {
      throw new IllegalArgumentException("durationNanos must be non-negative");
    }
    int stageIndex = stage.ordinal();
    int cursor = jniStageCursors[stageIndex];
    jniStageDurationsNanos[stageIndex][cursor] = durationNanos;
    jniStageCursors[stageIndex] = (cursor + 1) % CAPACITY;
    if (jniStageCounts[stageIndex] < CAPACITY) {
      jniStageCounts[stageIndex]++;
    }
  }

  /**
   * 记录一次主线程业务阶段耗时。
   *
   * @param stage 稳定阶段标识
   * @param durationNanos 非负纳秒耗时
   */
  public void recordUiStage(RuntimeUiStageV1 stage, long durationNanos) {
    if (stage == null) {
      throw new IllegalArgumentException("stage must not be null");
    }
    if (durationNanos < 0L) {
      throw new IllegalArgumentException("durationNanos must be non-negative");
    }
    int stageIndex = stage.ordinal();
    int cursor = uiStageCursors[stageIndex];
    uiStageDurationsNanos[stageIndex][cursor] = durationNanos;
    uiStageCursors[stageIndex] = (cursor + 1) % CAPACITY;
    if (uiStageCounts[stageIndex] < CAPACITY) {
      uiStageCounts[stageIndex]++;
    }
  }

  /**
   * 记录一次游戏内持久化阶段耗时。
   *
   * @param stage 稳定阶段标识
   * @param durationNanos 非负纳秒耗时
   */
  public void recordPersistenceStage(RuntimePersistenceStageV1 stage, long durationNanos) {
    if (stage == null) {
      throw new IllegalArgumentException("stage must not be null");
    }
    if (durationNanos < 0L) {
      throw new IllegalArgumentException("durationNanos must be non-negative");
    }
    int stageIndex = stage.ordinal();
    int cursor = persistenceStageCursors[stageIndex];
    persistenceStageDurationsNanos[stageIndex][cursor] = durationNanos;
    persistenceStageCursors[stageIndex] = (cursor + 1) % CAPACITY;
    if (persistenceStageCounts[stageIndex] < CAPACITY) {
      persistenceStageCounts[stageIndex]++;
    }
  }

  /** 返回不持有内部数组引用的不可变统计快照。 */
  public SnapshotV1 snapshot() {
    long[] frames = Arrays.copyOf(frameIntervalsNanos, frameCount);
    long[] renders = Arrays.copyOf(renderDurationsNanos, renderCount);
    Arrays.sort(frames);
    Arrays.sort(renders);
    List<JniStageSnapshotV1> jniStages = new ArrayList<JniStageSnapshotV1>(JNI_STAGE_COUNT);
    RuntimeJniStageV1[] stages = RuntimeJniStageV1.values();
    for (int stageIndex = 0; stageIndex < JNI_STAGE_COUNT; stageIndex++) {
      int sampleCount = jniStageCounts[stageIndex];
      long[] durations = Arrays.copyOf(jniStageDurationsNanos[stageIndex], sampleCount);
      Arrays.sort(durations);
      jniStages.add(
          new JniStageSnapshotV1(
              stages[stageIndex],
              sampleCount,
              percentile(durations, 0.50d),
              percentile(durations, 0.95d),
              percentile(durations, 0.99d),
              mean(durations)));
    }
    List<PersistenceStageSnapshotV1> persistenceStages =
        new ArrayList<PersistenceStageSnapshotV1>(PERSISTENCE_STAGE_COUNT);
    RuntimePersistenceStageV1[] persistenceStageValues = RuntimePersistenceStageV1.values();
    for (int stageIndex = 0; stageIndex < PERSISTENCE_STAGE_COUNT; stageIndex++) {
      int sampleCount = persistenceStageCounts[stageIndex];
      long[] durations = Arrays.copyOf(persistenceStageDurationsNanos[stageIndex], sampleCount);
      Arrays.sort(durations);
      persistenceStages.add(
          new PersistenceStageSnapshotV1(
              persistenceStageValues[stageIndex],
              sampleCount,
              percentile(durations, 0.50d),
              percentile(durations, 0.95d),
              percentile(durations, 0.99d),
              mean(durations)));
    }
    List<UiStageSnapshotV1> uiStages = new ArrayList<UiStageSnapshotV1>(UI_STAGE_COUNT);
    RuntimeUiStageV1[] uiStageValues = RuntimeUiStageV1.values();
    for (int stageIndex = 0; stageIndex < UI_STAGE_COUNT; stageIndex++) {
      int sampleCount = uiStageCounts[stageIndex];
      long[] durations = Arrays.copyOf(uiStageDurationsNanos[stageIndex], sampleCount);
      Arrays.sort(durations);
      uiStages.add(
          new UiStageSnapshotV1(
              uiStageValues[stageIndex],
              sampleCount,
              percentile(durations, 0.50d),
              percentile(durations, 0.95d),
              percentile(durations, 0.99d),
              mean(durations)));
    }
    Runtime runtime = Runtime.getRuntime();
    long heapUsed = runtime.totalMemory() - runtime.freeMemory();
    long elapsedNanos = Math.max(0L, System.nanoTime() - startedNanos);
    return new SnapshotV1(
        frameCount,
        percentile(frames, 0.50d),
        percentile(frames, 0.95d),
        percentile(frames, 0.99d),
        mean(frames),
        renderCount,
        percentile(renders, 0.50d),
        percentile(renders, 0.95d),
        percentile(renders, 0.99d),
        mean(renders),
        elapsedNanos,
        Math.max(0L, gcCollectionCount() - gcCollectionsAtStart),
        Math.max(0L, gcCollectionTimeMillis() - gcTimeMillisAtStart),
        heapUsed,
        runtime.totalMemory(),
        runtime.maxMemory(),
        runtime.availableProcessors(),
        Collections.unmodifiableList(jniStages),
        Collections.unmodifiableList(uiStages),
        Collections.unmodifiableList(persistenceStages));
  }

  private long gcCollectionCount() {
    long total = 0L;
    for (GarbageCollectorMXBean collector : collectors) {
      long value = collector.getCollectionCount();
      if (value > 0L) {
        total += value;
      }
    }
    return total;
  }

  private long gcCollectionTimeMillis() {
    long total = 0L;
    for (GarbageCollectorMXBean collector : collectors) {
      long value = collector.getCollectionTime();
      if (value > 0L) {
        total += value;
      }
    }
    return total;
  }

  private static long percentile(long[] sorted, double fraction) {
    if (sorted.length == 0) {
      return -1L;
    }
    int index = (int) Math.ceil(sorted.length * fraction) - 1;
    return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
  }

  private static long mean(long[] sorted) {
    if (sorted.length == 0) {
      return -1L;
    }
    long total = 0L;
    for (long value : sorted) {
      total += value;
    }
    return total / sorted.length;
  }

  /** 单个 JNI 阶段的不可变统计快照；无样本时百分位和均值为 -1。 */
  public static final class JniStageSnapshotV1 {
    private final RuntimeJniStageV1 stage;
    private final int sampleCount;
    private final long p50Nanos;
    private final long p95Nanos;
    private final long p99Nanos;
    private final long meanNanos;

    private JniStageSnapshotV1(
        RuntimeJniStageV1 stage,
        int sampleCount,
        long p50Nanos,
        long p95Nanos,
        long p99Nanos,
        long meanNanos) {
      this.stage = stage;
      this.sampleCount = sampleCount;
      this.p50Nanos = p50Nanos;
      this.p95Nanos = p95Nanos;
      this.p99Nanos = p99Nanos;
      this.meanNanos = meanNanos;
    }

    public RuntimeJniStageV1 stage() {
      return stage;
    }

    public int sampleCount() {
      return sampleCount;
    }

    public long p50Nanos() {
      return p50Nanos;
    }

    public long p95Nanos() {
      return p95Nanos;
    }

    public long p99Nanos() {
      return p99Nanos;
    }

    public long meanNanos() {
      return meanNanos;
    }
  }

  /** 单个持久化阶段的不可变统计快照；无样本时百分位和均值为 -1。 */
  public static final class PersistenceStageSnapshotV1 {
    private final RuntimePersistenceStageV1 stage;
    private final int sampleCount;
    private final long p50Nanos;
    private final long p95Nanos;
    private final long p99Nanos;
    private final long meanNanos;

    private PersistenceStageSnapshotV1(
        RuntimePersistenceStageV1 stage,
        int sampleCount,
        long p50Nanos,
        long p95Nanos,
        long p99Nanos,
        long meanNanos) {
      this.stage = stage;
      this.sampleCount = sampleCount;
      this.p50Nanos = p50Nanos;
      this.p95Nanos = p95Nanos;
      this.p99Nanos = p99Nanos;
      this.meanNanos = meanNanos;
    }

    public RuntimePersistenceStageV1 stage() {
      return stage;
    }

    public int sampleCount() {
      return sampleCount;
    }

    public long p50Nanos() {
      return p50Nanos;
    }

    public long p95Nanos() {
      return p95Nanos;
    }

    public long p99Nanos() {
      return p99Nanos;
    }

    public long meanNanos() {
      return meanNanos;
    }
  }

  /** 主线程业务阶段的不可变统计快照；无样本时百分位和均值为 -1。 */
  public static final class UiStageSnapshotV1 {
    private final RuntimeUiStageV1 stage;
    private final int sampleCount;
    private final long p50Nanos;
    private final long p95Nanos;
    private final long p99Nanos;
    private final long meanNanos;

    private UiStageSnapshotV1(
        RuntimeUiStageV1 stage,
        int sampleCount,
        long p50Nanos,
        long p95Nanos,
        long p99Nanos,
        long meanNanos) {
      this.stage = stage;
      this.sampleCount = sampleCount;
      this.p50Nanos = p50Nanos;
      this.p95Nanos = p95Nanos;
      this.p99Nanos = p99Nanos;
      this.meanNanos = meanNanos;
    }

    public RuntimeUiStageV1 stage() {
      return stage;
    }

    public int sampleCount() {
      return sampleCount;
    }

    public long p50Nanos() {
      return p50Nanos;
    }

    public long p95Nanos() {
      return p95Nanos;
    }

    public long p99Nanos() {
      return p99Nanos;
    }

    public long meanNanos() {
      return meanNanos;
    }
  }

  /** 不可变性能采样快照；无样本的百分位/均值为 -1。 */
  public static final class SnapshotV1 {
    private final int frameSampleCount;
    private final long frameP50Nanos;
    private final long frameP95Nanos;
    private final long frameP99Nanos;
    private final long frameMeanNanos;
    private final int renderSampleCount;
    private final long renderP50Nanos;
    private final long renderP95Nanos;
    private final long renderP99Nanos;
    private final long renderMeanNanos;
    private final long elapsedNanos;
    private final long gcCollections;
    private final long gcTimeMillis;
    private final long heapUsedBytes;
    private final long heapCommittedBytes;
    private final long heapMaxBytes;
    private final int availableProcessors;
    private final List<JniStageSnapshotV1> jniStages;
    private final List<UiStageSnapshotV1> uiStages;
    private final List<PersistenceStageSnapshotV1> persistenceStages;

    private SnapshotV1(
        int frameSampleCount,
        long frameP50Nanos,
        long frameP95Nanos,
        long frameP99Nanos,
        long frameMeanNanos,
        int renderSampleCount,
        long renderP50Nanos,
        long renderP95Nanos,
        long renderP99Nanos,
        long renderMeanNanos,
        long elapsedNanos,
        long gcCollections,
        long gcTimeMillis,
        long heapUsedBytes,
        long heapCommittedBytes,
        long heapMaxBytes,
        int availableProcessors,
        List<JniStageSnapshotV1> jniStages,
        List<UiStageSnapshotV1> uiStages,
        List<PersistenceStageSnapshotV1> persistenceStages) {
      this.frameSampleCount = frameSampleCount;
      this.frameP50Nanos = frameP50Nanos;
      this.frameP95Nanos = frameP95Nanos;
      this.frameP99Nanos = frameP99Nanos;
      this.frameMeanNanos = frameMeanNanos;
      this.renderSampleCount = renderSampleCount;
      this.renderP50Nanos = renderP50Nanos;
      this.renderP95Nanos = renderP95Nanos;
      this.renderP99Nanos = renderP99Nanos;
      this.renderMeanNanos = renderMeanNanos;
      this.elapsedNanos = elapsedNanos;
      this.gcCollections = gcCollections;
      this.gcTimeMillis = gcTimeMillis;
      this.heapUsedBytes = heapUsedBytes;
      this.heapCommittedBytes = heapCommittedBytes;
      this.heapMaxBytes = heapMaxBytes;
      this.availableProcessors = availableProcessors;
      this.jniStages = jniStages;
      this.uiStages = uiStages;
      this.persistenceStages = persistenceStages;
    }

    public int frameSampleCount() {
      return frameSampleCount;
    }

    public long frameP50Nanos() {
      return frameP50Nanos;
    }

    public long frameP95Nanos() {
      return frameP95Nanos;
    }

    public long frameP99Nanos() {
      return frameP99Nanos;
    }

    public long frameMeanNanos() {
      return frameMeanNanos;
    }

    public int renderSampleCount() {
      return renderSampleCount;
    }

    public long renderP50Nanos() {
      return renderP50Nanos;
    }

    public long renderP95Nanos() {
      return renderP95Nanos;
    }

    public long renderP99Nanos() {
      return renderP99Nanos;
    }

    public long renderMeanNanos() {
      return renderMeanNanos;
    }

    public long elapsedNanos() {
      return elapsedNanos;
    }

    public long gcCollections() {
      return gcCollections;
    }

    public long gcTimeMillis() {
      return gcTimeMillis;
    }

    public long heapUsedBytes() {
      return heapUsedBytes;
    }

    public long heapCommittedBytes() {
      return heapCommittedBytes;
    }

    public long heapMaxBytes() {
      return heapMaxBytes;
    }

    public int availableProcessors() {
      return availableProcessors;
    }

    /** 按稳定枚举顺序返回五个 JNI 阶段的不可变统计。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification =
            "The list is wrapped with Collections.unmodifiableList and its stage snapshots are"
                + " immutable.")
    public List<JniStageSnapshotV1> jniStages() {
      return jniStages;
    }

    /** 按稳定枚举顺序返回主线程业务阶段的不可变统计。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification =
            "The list is wrapped with Collections.unmodifiableList and its stage snapshots are"
                + " immutable.")
    public List<UiStageSnapshotV1> uiStages() {
      return uiStages;
    }

    /** 按稳定枚举顺序返回五个持久化阶段的不可变统计。 */
    @SuppressFBWarnings(
        value = "EI_EXPOSE_REP",
        justification =
            "The list is wrapped with Collections.unmodifiableList and its stage snapshots are"
                + " immutable.")
    public List<PersistenceStageSnapshotV1> persistenceStages() {
      return persistenceStages;
    }

    /** 返回平均帧间隔对应的 FPS；没有样本时为 -1。 */
    public double averageFps() {
      return frameMeanNanos > 0L ? 1_000_000_000.0d / frameMeanNanos : -1.0d;
    }
  }
}
