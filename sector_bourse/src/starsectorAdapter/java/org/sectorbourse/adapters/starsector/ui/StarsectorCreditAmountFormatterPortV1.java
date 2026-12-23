/*
 * 职责：把信用点展示格式化请求转发给无状态 Rust ABI63 typed 操作，并缓存纯显示结果。
 * 边界：缓存满时只淘汰可重算文本，不截断业务数据；不计算缩写、舍入或后缀选择。
 * 失败语义：畸形协议抛出 IllegalStateException，原始金融数值保持不变。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp063FormatCreditAmountRequestV1T;
import sxb.protocol.SxbOp063FormatCreditAmountResultV1T;

/** 信用点展示格式化的 Starsector Rust 端口。 */
public final class StarsectorCreditAmountFormatterPortV1 implements CreditAmountFormatterPortV1 {
  /** 仅用于减少重复 JNI 的展示缓存；淘汰后按同一输入重算。 */
  private static final int DISPLAY_CACHE_ENTRIES = 4_096;

  private enum Mode {
    COMPACT,
    COMPACT_CREDITS,
    FULL
  }

  private final boolean abbreviateLargeAmounts;
  private final Function<SxbOp063FormatCreditAmountRequestV1T, SxbOp063FormatCreditAmountResultV1T>
      nativeCall;
  private final Map<CacheKey, String> displayCache = new DisplayCache();

  /** 创建使用生产 JNI 边界的格式化器。 */
  public StarsectorCreditAmountFormatterPortV1(boolean abbreviateLargeAmounts) {
    this(abbreviateLargeAmounts, StarsectorCreditAmountFormatterPortV1::invokeTyped);
  }

  /** 使用显式原生调用函数创建格式化器，供离线协议测试。 */
  StarsectorCreditAmountFormatterPortV1(
      boolean abbreviateLargeAmounts,
      Function<SxbOp063FormatCreditAmountRequestV1T, SxbOp063FormatCreditAmountResultV1T>
          nativeCall) {
    this.abbreviateLargeAmounts = abbreviateLargeAmounts;
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public String compact(long minorUnits) {
    return format(minorUnits, Mode.COMPACT);
  }

  @Override
  public String compactCredits(long minorUnits) {
    return format(minorUnits, Mode.COMPACT_CREDITS);
  }

  @Override
  public String full(long minorUnits) {
    return format(minorUnits, Mode.FULL);
  }

  private String format(long minorUnits, Mode mode) {
    CacheKey key = new CacheKey(minorUnits, mode);
    synchronized (displayCache) {
      String cached = displayCache.get(key);
      if (cached != null) {
        return cached;
      }
    }
    SxbOp063FormatCreditAmountRequestV1T request = new SxbOp063FormatCreditAmountRequestV1T();
    request.setMinorUnits(minorUnits);
    request.setAbbreviateLargeAmounts(abbreviateLargeAmounts);
    request.setMode(mode.name());
    SxbOp063FormatCreditAmountResultV1T result = nativeCall.apply(request);
    if (result == null || result.getText() == null || result.getText().isEmpty()) {
      throw new IllegalStateException("credit amount format result is invalid");
    }
    String formatted = result.getText();
    synchronized (displayCache) {
      displayCache.put(key, formatted);
    }
    return formatted;
  }

  private static SxbOp063FormatCreditAmountResultV1T invokeTyped(
      SxbOp063FormatCreditAmountRequestV1T request) {
    ResponseEnvelopeV1T response =
        LiveRuntimeTypedInvocationV1.invoke(
            LiveOperation.FORMAT_CREDIT_AMOUNT,
            request,
            LiveRuntimeOperationContextV1.Origin.OBSERVER,
            "format-credit-amount:" + request.getMinorUnits() + ":" + request.getMode());
    LiveRuntimeTypedOperationV1.requireStatus(response, LiveStatus.FORMATTED);
    return GeneratedLiveOperationBindingsV1.requireResultOp063(response);
  }

  private static final class CacheKey {
    private final long minorUnits;
    private final Mode mode;

    private CacheKey(long minorUnits, Mode mode) {
      this.minorUnits = minorUnits;
      this.mode = mode;
    }

    @Override
    public boolean equals(Object other) {
      if (!(other instanceof CacheKey)) {
        return false;
      }
      CacheKey that = (CacheKey) other;
      return minorUnits == that.minorUnits && mode == that.mode;
    }

    @Override
    public int hashCode() {
      return Objects.hash(Long.valueOf(minorUnits), mode);
    }
  }

  /** 仅保存可重算显示文本的访问序缓存。 */
  private static final class DisplayCache extends LinkedHashMap<CacheKey, String> {
    private static final long serialVersionUID = 1L;

    private DisplayCache() {
      super(128, 0.75f, true);
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<CacheKey, String> eldest) {
      return size() > DISPLAY_CACHE_ENTRIES;
    }
  }
}
