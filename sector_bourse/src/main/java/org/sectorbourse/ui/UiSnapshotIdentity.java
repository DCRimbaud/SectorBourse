/*
 * 职责：定义所有终端区域共享的已提交 UI 快照身份。
 * 输入/输出：schema、产品阶段、代际、tick/day、快照哈希和只读标志输出不可变身份。
 * 不变量：时间和哈希格式固定；同一帧的不同区域必须复用同一身份。
 * 边界：本值不代表账本或存档真相，只证明 UI 读取来自哪个已提交视图。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import java.util.regex.Pattern;

/** 所有终端区域共享的不可变已提交快照身份。 */
public final class UiSnapshotIdentity {
  private static final Pattern HASH_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
  private static final Pattern STABLE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

  /** UI 视图模型结构版本。 */
  private final int uiSchemaVersion;

  /** 当前产品阶段稳定标识。 */
  private final String productStage;

  /** 已提交存档代际标识。 */
  private final String generationId;

  /** 快照对应的已提交 tick。 */
  private final long committedTick;

  /** 快照对应的已提交游戏日。 */
  private final long committedDay;

  /** 跨区域一致性校验使用的 SHA-256 快照哈希。 */
  private final String snapshotHash;

  /** 当前快照是否锁定全部写操作。 */
  private final boolean readOnly;

  /** 创建已提交 UI 快照身份；schema、标识、时间和快照哈希必须有效。 */
  public UiSnapshotIdentity(
      int uiSchemaVersion,
      String productStage,
      String generationId,
      long committedTick,
      long committedDay,
      String snapshotHash,
      boolean readOnly) {
    if (uiSchemaVersion <= 0) {
      throw new IllegalArgumentException("uiSchemaVersion must be positive");
    }
    if (committedTick < 0L || committedDay < 0L) {
      throw new IllegalArgumentException("committed time fields must be non-negative");
    }
    requireStableId(productStage, "productStage");
    requireStableId(generationId, "generationId");
    Objects.requireNonNull(snapshotHash, "snapshotHash");
    if (!HASH_PATTERN.matcher(snapshotHash).matches()) {
      throw new IllegalArgumentException("snapshotHash must be lower-case SHA-256");
    }
    this.uiSchemaVersion = uiSchemaVersion;
    this.productStage = productStage;
    this.generationId = generationId;
    this.committedTick = committedTick;
    this.committedDay = committedDay;
    this.snapshotHash = snapshotHash;
    this.readOnly = readOnly;
  }

  private static void requireStableId(String value, String name) {
    Objects.requireNonNull(value, name);
    if (!STABLE_ID_PATTERN.matcher(value).matches()) {
      throw new IllegalArgumentException("invalid " + name + ": " + value);
    }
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

  public long committedTick() {
    return committedTick;
  }

  public long committedDay() {
    return committedDay;
  }

  public String snapshotHash() {
    return snapshotHash;
  }

  public boolean isReadOnly() {
    return readOnly;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof UiSnapshotIdentity)) {
      return false;
    }
    UiSnapshotIdentity that = (UiSnapshotIdentity) other;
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
    return Objects.hash(
        Integer.valueOf(uiSchemaVersion),
        productStage,
        generationId,
        Long.valueOf(committedTick),
        Long.valueOf(committedDay),
        snapshotHash,
        Boolean.valueOf(readOnly));
  }
}
