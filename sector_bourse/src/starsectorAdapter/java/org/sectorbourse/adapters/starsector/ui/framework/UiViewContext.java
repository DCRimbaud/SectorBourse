/*
 * 职责：携带页面绑定和 Action 共享的 schema、代际、快照、tick/day 与只读状态。
 * 边界：上下文只证明显式提交身份，不包含业务内容或持久化句柄。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.regex.Pattern;

/** 同一页面 ViewModel 与 Action 共享的不可变已提交快照上下文。 */
public final class UiViewContext {
  private static final Pattern STABLE_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");
  private static final Pattern SNAPSHOT_HASH = Pattern.compile("^[0-9a-f]{64}$");

  /** 页面绑定使用的 UI schema 版本。 */
  private final int uiSchemaVersion;

  /** 当前产品阶段稳定标识。 */
  private final String productStage;

  /** 已提交存档代际标识。 */
  private final String generationId;

  /** 跨区域共享的已提交快照哈希。 */
  private final String snapshotHash;

  /** 快照对应 tick。 */
  private final long committedTick;

  /** 快照对应游戏日。 */
  private final long committedDay;

  /** 当前上下文是否锁定写入。 */
  private final boolean readOnly;

  /** 创建已提交上下文；标识、时间或快照哈希非法时拒绝构造。 */
  public UiViewContext(
      int uiSchemaVersion,
      String productStage,
      String generationId,
      String snapshotHash,
      long committedTick,
      long committedDay,
      boolean readOnly) {
    if (uiSchemaVersion <= 0) {
      throw new IllegalArgumentException("uiSchemaVersion must be positive");
    }
    if (committedTick < 0L || committedDay < 0L) {
      throw new IllegalArgumentException("committed time fields must be non-negative");
    }
    this.uiSchemaVersion = uiSchemaVersion;
    this.productStage = stableId(productStage, "productStage");
    this.generationId = stableId(generationId, "generationId");
    Objects.requireNonNull(snapshotHash, "snapshotHash");
    if (!SNAPSHOT_HASH.matcher(snapshotHash).matches()) {
      throw new IllegalArgumentException("snapshotHash must be lower-case SHA-256");
    }
    this.snapshotHash = snapshotHash;
    this.committedTick = committedTick;
    this.committedDay = committedDay;
    this.readOnly = readOnly;
  }

  public int uiSchemaVersion() {
    return uiSchemaVersion;
  }

  public String productStage() {
    return productStage;
  }

  public String generationId() {
    return generationId;
  }

  public String snapshotHash() {
    return snapshotHash;
  }

  public long committedTick() {
    return committedTick;
  }

  public long committedDay() {
    return committedDay;
  }

  public boolean isReadOnly() {
    return readOnly;
  }

  /** 判断两个上下文是否指向同一已提交快照。 */
  public boolean matches(UiViewContext other) {
    return equals(other);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof UiViewContext)) {
      return false;
    }
    UiViewContext that = (UiViewContext) other;
    return uiSchemaVersion == that.uiSchemaVersion
        && committedTick == that.committedTick
        && committedDay == that.committedDay
        && readOnly == that.readOnly
        && productStage.equals(that.productStage)
        && generationId.equals(that.generationId)
        && snapshotHash.equals(that.snapshotHash);
  }

  @Override
  public int hashCode() {
    int result = uiSchemaVersion;
    result = 31 * result + productStage.hashCode();
    result = 31 * result + generationId.hashCode();
    result = 31 * result + snapshotHash.hashCode();
    result = 31 * result + (int) (committedTick ^ (committedTick >>> 32));
    result = 31 * result + (int) (committedDay ^ (committedDay >>> 32));
    result = 31 * result + (readOnly ? 1 : 0);
    return result;
  }

  private static String stableId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException("invalid " + label + ": " + value);
    }
    return value;
  }
}
