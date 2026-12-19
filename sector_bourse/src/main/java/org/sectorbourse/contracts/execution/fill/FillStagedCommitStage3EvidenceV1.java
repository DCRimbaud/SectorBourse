// 一笔 Stage 3 现金成交的不可变已提交批次证据，将成交绑定到暂存前的确切批次版本与载荷。
// 记录账户、发布前批次版本与 SHA-256 载荷哈希、完整批次列表；卖出额外携带被消耗的 FIFO 批次及账面金额，买入时消耗列表为空且金额为零。
// 构造时校验标识符长度、非负版本、小写 SHA-256 哈希与非负金额，并计算字段完整的规范证据哈希。
// 该值仅为审计证据而非提交能力，进入 Stage 3 发布路径必须持有协调方签发的许可。
// 哈希采用长度前缀 UTF-8 编码逐字段更新，SHA-256 不可用时抛出 IllegalStateException。

package org.sectorbourse.contracts.execution.fill;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.contracts.account.PositionLotV1;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 针对一笔 Stage 3 现金成交的不可变已提交批次证据。
 *
 * <p>该证据将成交绑定到暂存之前存在的确切账户批次版本和载荷。卖出还会携带 被消耗的确切 FIFO 批次及其账面金额。该值是审计证据，而非提交能力；只有协调方签发的许可才能进入 Stage 3
 * 发布路径。 （无正文）
 */
public final class FillStagedCommitStage3EvidenceV1 {
  private final String accountId;
  private final long committedLotVersion;
  private final String committedLotPayloadHash;
  private final List<PositionLotV1> committedLots;
  private final List<PositionLotV1> consumedLots;
  private final Money carryingAmount;
  private final String instrumentId;
  private final String evidenceHash;

  /**
   * 创建一个不可变的 Stage 3 批次证据值。
   *
   * @param accountId 所属账户标识
   * @param committedLotVersion 发布前的已提交批次版本
   * @param committedLotPayloadHash 小写的已提交批次载荷哈希
   * @param committedLots 完整的发布前批次列表
   * @param consumedLots 卖出所消耗的确切 FIFO 批次，买入则为空
   * @param carryingAmount 确切消耗的账面金额，买入则为零
   * @param instrumentId 交易标的标识
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果版本、哈希或批次值无效
   */
  public FillStagedCommitStage3EvidenceV1(
      String accountId,
      long committedLotVersion,
      String committedLotPayloadHash,
      List<PositionLotV1> committedLots,
      List<PositionLotV1> consumedLots,
      Money carryingAmount,
      String instrumentId) {
    this.accountId = FillContractText.requireIdentifier(accountId, "accountId", 64);
    if (committedLotVersion < 0L) {
      throw new IllegalArgumentException("committedLotVersion must be non-negative");
    }
    this.committedLotVersion = committedLotVersion;
    this.committedLotPayloadHash =
        FillContractText.requireSha256(committedLotPayloadHash, "committedLotPayloadHash");
    this.committedLots = copyLots(committedLots, "committedLots");
    this.consumedLots = copyLots(consumedLots, "consumedLots");
    this.carryingAmount = Objects.requireNonNull(carryingAmount, "carryingAmount");
    if (carryingAmount.isNegative()) {
      throw new IllegalArgumentException("carryingAmount must be non-negative");
    }
    this.instrumentId = FillContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.evidenceHash = computeHash();
  }

  /**
   * 返回所属账户标识。
   *
   * @return 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回发布前的已提交批次版本。
   *
   * @return 非负版本
   */
  public long committedLotVersion() {
    return committedLotVersion;
  }

  /**
   * 返回已提交批次载荷哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String committedLotPayloadHash() {
    return committedLotPayloadHash;
  }

  /**
   * 返回完整的不可变发布前批次列表。
   *
   * @return 不可变批次列表
   */
  public List<PositionLotV1> committedLots() {
    return Collections.unmodifiableList(new ArrayList<PositionLotV1>(committedLots));
  }

  /**
   * 返回卖出所消耗的确切 FIFO 批次。
   *
   * @return 不可变的已消耗批次列表，买入则为空
   */
  public List<PositionLotV1> consumedLots() {
    return Collections.unmodifiableList(new ArrayList<PositionLotV1>(consumedLots));
  }

  /**
   * 返回确切消耗的账面金额。
   *
   * @return 非负账面金额
   */
  public Money carryingAmount() {
    return carryingAmount;
  }

  /**
   * 返回交易标的标识。
   *
   * @return 标的标识
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回规范证据哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String evidenceHash() {
    return evidenceHash;
  }

  /**
   * 返回已消耗批次所表示的总数量。
   *
   * @return 非负已消耗数量
   */
  public long consumedQuantity() {
    long quantity = 0L;
    for (PositionLotV1 lot : consumedLots) {
      quantity = Math.addExact(quantity, lot.signedQuantity());
    }
    return quantity;
  }

  /** {@inheritDoc} */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof FillStagedCommitStage3EvidenceV1)) {
      return false;
    }
    FillStagedCommitStage3EvidenceV1 that = (FillStagedCommitStage3EvidenceV1) other;
    return committedLotVersion == that.committedLotVersion
        && accountId.equals(that.accountId)
        && committedLotPayloadHash.equals(that.committedLotPayloadHash)
        && committedLots.equals(that.committedLots)
        && consumedLots.equals(that.consumedLots)
        && carryingAmount.equals(that.carryingAmount)
        && instrumentId.equals(that.instrumentId)
        && evidenceHash.equals(that.evidenceHash);
  }

  /** {@inheritDoc} */
  @Override
  public int hashCode() {
    return Objects.hash(
        accountId,
        committedLotVersion,
        committedLotPayloadHash,
        committedLots,
        consumedLots,
        carryingAmount,
        instrumentId,
        evidenceHash);
  }

  /** 复制并校验一个持仓批次列表。 */
  private static List<PositionLotV1> copyLots(List<PositionLotV1> source, String label) {
    Objects.requireNonNull(source, label);
    List<PositionLotV1> copied = new ArrayList<PositionLotV1>(source.size());
    for (PositionLotV1 lot : source) {
      copied.add(Objects.requireNonNull(lot, "lot"));
    }
    return Collections.unmodifiableList(copied);
  }

  /** 在不暴露通用编码器的情况下计算字段完整的证据哈希。 */
  private String computeHash() {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      update(digest, "FILL_STAGE3_LOT_EVIDENCE_V1");
      update(digest, accountId);
      update(digest, Long.toString(committedLotVersion));
      update(digest, committedLotPayloadHash);
      update(digest, instrumentId);
      update(digest, Long.toString(carryingAmount.minorUnits()));
      update(digest, Integer.toString(committedLots.size()));
      for (PositionLotV1 lot : committedLots) {
        updateLot(digest, lot);
      }
      update(digest, Integer.toString(consumedLots.size()));
      for (PositionLotV1 lot : consumedLots) {
        updateLot(digest, lot);
      }
      byte[] encoded = digest.digest();
      StringBuilder result = new StringBuilder(encoded.length * 2);
      for (byte value : encoded) {
        result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
        result.append(Character.forDigit(value & 0x0f, 16));
      }
      return result.toString();
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  /** 将一个批次加入规范证据哈希。 */
  private static void updateLot(MessageDigest digest, PositionLotV1 lot) {
    update(digest, lot.lotId());
    update(digest, lot.instrumentId());
    update(digest, Long.toString(lot.signedQuantity()));
    update(digest, Long.toString(lot.openedTick()));
    update(digest, Long.toString(lot.costPerUnit().minorUnits()));
    update(digest, lot.sourceFillId());
  }

  /** 加入一个以长度为前缀的 UTF-8 值。 */
  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }
}
