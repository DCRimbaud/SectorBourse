/*
 * 职责：把活动 Rust authority 的产品目录指数水平映射为终端只读视图。
 * 边界：只调用 owner-thread 只读指数端口；不创建可交易市场，也不提交订单。
 * 失败语义：会话类型不匹配、运行时空或原生读取异常均返回空。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustAuthoritativeCashSessionV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustCashTradingReadPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.RustTradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;

/** 从活动 Rust bound session 读取指数水平的 UI 适配器。 */
final class StarsectorIndexLevelUiProvider implements IndexLevelUiProvider {
  private static final Logger LOG = Logger.getLogger(StarsectorIndexLevelUiProvider.class);
  private static final long FAILURE_LOG_INTERVAL_MILLIS = 30_000L;

  private final TradingSessionProvider sessionProvider;
  private long lastFailureLogMillis;

  StarsectorIndexLevelUiProvider(TradingSessionProvider sessionProvider) {
    this.sessionProvider = Objects.requireNonNull(sessionProvider, "sessionProvider");
  }

  @Override
  public Optional<IndexLevelUiViewV1> read() {
    try {
      Optional<? extends TradingRuntimeSessionV1> session = sessionProvider.read();
      if (!session.isPresent() || !(session.get() instanceof RustTradingRuntimeSessionV1)) {
        return Optional.empty();
      }
      RustCashTradingReadPortV1 readPort =
          ((RustTradingRuntimeSessionV1) session.get()).cashSession();
      if (!(readPort instanceof RustAuthoritativeCashSessionV1)) {
        return Optional.empty();
      }
      Optional<LiveRuntimeClientV1.ProductIndexLevelsViewV1> source =
          ((RustAuthoritativeCashSessionV1) readPort).productIndexLevels();
      return source.isPresent() ? Optional.of(map(source.get())) : Optional.empty();
    } catch (RuntimeException | LinkageError failure) {
      logFailure(failure);
      return Optional.empty();
    }
  }

  private void logFailure(Throwable failure) {
    long now = System.currentTimeMillis();
    if (now - lastFailureLogMillis < FAILURE_LOG_INTERVAL_MILLIS) {
      return;
    }
    lastFailureLogMillis = now;
    LOG.warn("[SXB][INDEX][UI] Index level read failed closed.", failure);
  }

  private static IndexLevelUiViewV1 map(LiveRuntimeClientV1.ProductIndexLevelsViewV1 source) {
    List<IndexLevelV1> indices = new ArrayList<IndexLevelV1>(source.indices().size());
    for (LiveRuntimeClientV1.ProductIndexLevelViewV1 index : source.indices()) {
      Kind kind = kind(index.kind());
      Status status = status(index.status());
      OptionalLong level =
          index.levelRaw() == null
              ? OptionalLong.empty()
              : OptionalLong.of(index.levelRaw().longValue());
      indices.add(
          new IndexLevelV1(index.indexId(), kind, status, level, index.missingComponentIds()));
    }
    return new IndexLevelUiViewV1(
        source.observation().sequence(), source.catalogStateHash(), source.gameDay(), indices);
  }

  static Kind kind(String value) {
    try {
      return Kind.valueOf(requireText(value, "indexKind"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalArgumentException("index kind is unsupported", failure);
    }
  }

  static Status status(String value) {
    try {
      return Status.valueOf(requireText(value, "indexStatus"));
    } catch (IllegalArgumentException failure) {
      throw new IllegalArgumentException("index status is unsupported", failure);
    }
  }

  private static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isEmpty()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return value;
  }
}
