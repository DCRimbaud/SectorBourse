/*
 * 职责：把信用点展示格式化请求转发给无状态 Rust ABI63，并缓存纯显示结果。
 * 边界：缓存满时只淘汰可重算文本，不截断业务数据；不计算缩写、舍入或后缀选择。
 * 失败语义：畸形协议抛出 IllegalStateException，原始金融数值保持不变。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;

/** 信用点展示格式化的 Starsector Rust 端口。 */
public final class StarsectorCreditAmountFormatterPortV1 implements CreditAmountFormatterPortV1 {
  private static final long SCHEMA_VERSION = 1L;

  /** 仅用于减少重复 JNI 的展示缓存；淘汰后按同一输入重算。 */
  private static final int DISPLAY_CACHE_ENTRIES = 4_096;

  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList("schemaVersion", "status", "text", "diagnosticCode")));

  private enum Mode {
    COMPACT,
    COMPACT_CREDITS,
    FULL
  }

  private final boolean abbreviateLargeAmounts;
  private final UnaryOperator<String> nativeCall;
  private final Map<CacheKey, String> displayCache = new DisplayCache();

  /** 创建使用生产 JNI 边界的格式化器。 */
  public StarsectorCreditAmountFormatterPortV1(boolean abbreviateLargeAmounts) {
    this(abbreviateLargeAmounts, SectorBourseNativeBridge::formatCreditAmount);
  }

  /** 使用显式原生调用函数创建格式化器，供离线协议测试。 */
  StarsectorCreditAmountFormatterPortV1(
      boolean abbreviateLargeAmounts, UnaryOperator<String> nativeCall) {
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
    String request = requestJson(minorUnits, abbreviateLargeAmounts, mode);
    String response = nativeCall.apply(request);
    String formatted = parseResponse(response);
    synchronized (displayCache) {
      displayCache.put(key, formatted);
    }
    return formatted;
  }

  static String requestJson(long minorUnits, boolean abbreviateLargeAmounts, Mode mode) {
    return "{\"minorUnits\":"
        + minorUnits
        + ",\"abbreviateLargeAmounts\":"
        + abbreviateLargeAmounts
        + ",\"mode\":\""
        + mode.name()
        + "\"}";
  }

  static String parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("credit amount format response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("credit amount format response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("credit amount format response fields are not canonical");
    }
    Object schema = root.get("schemaVersion");
    if (!(schema instanceof Long) || ((Long) schema).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("credit amount format response schema is unsupported");
    }
    Object status = root.get("status");
    Object text = root.get("text");
    Object diagnostic = root.get("diagnosticCode");
    if (!"FORMATTED".equals(status)
        || !(text instanceof String)
        || ((String) text).isEmpty()
        || diagnostic != null) {
      throw new IllegalStateException("credit amount format response is invalid");
    }
    return (String) text;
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
