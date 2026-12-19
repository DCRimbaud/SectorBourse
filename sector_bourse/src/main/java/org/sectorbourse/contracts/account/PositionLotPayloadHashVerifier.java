// 从完整已提交持仓批次列表重新计算规范载荷哈希，并与已存储哈希比对，用于检测批次载荷被篡改或截断。
// 哈希输入按账户标识、版本号、各批次的标识、标的、数量、开仓 tick、每单位成本与来源成交标识顺序拼接，每段前置四字节大端长度，编码为 UTF-8。
// 输出为小写十六进制 SHA-256 字符串；matches 方法先校验已存储哈希格式再比较，输入非法时抛出异常而非返回不匹配。
// 纯静态无状态工具，线程安全；SHA-256 缺失视为运行环境损坏，以 IllegalStateException 失败。

package org.sectorbourse.contracts.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;

/** 单个已提交账户持仓批次载荷的类型化校验器。 */
public final class PositionLotPayloadHashVerifier {
  private PositionLotPayloadHashVerifier() {}

  /**
   * 从完整的已提交批次列表重新计算规范载荷哈希。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param version 非负的已提交批次版本
   * @param lots 完整的已提交批次列表
   * @return 小写 SHA-256 批次载荷哈希
   * @throws NullPointerException 如果 {@code accountId} 或 {@code lots} 为 {@code null}
   * @throws IllegalArgumentException 如果 {@code version} 为负数
   * @throws IllegalStateException 如果所需的 SHA-256 支持不可用
   */
  public static String recompute(String accountId, long version, List<PositionLotV1> lots) {
    String checkedAccount = AccountContractText.requireIdentifier(accountId, "accountId", 64);
    Objects.requireNonNull(lots, "lots");
    if (version < 0L) {
      throw new IllegalArgumentException("version must be non-negative");
    }
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
    update(digest, checkedAccount);
    update(digest, Long.toString(version));
    for (PositionLotV1 lot : lots) {
      PositionLotV1 checkedLot = Objects.requireNonNull(lot, "lot");
      update(digest, checkedLot.lotId());
      update(digest, checkedLot.instrumentId());
      update(digest, Long.toString(checkedLot.signedQuantity()));
      update(digest, Long.toString(checkedLot.openedTick()));
      update(digest, Long.toString(checkedLot.costPerUnit().minorUnits()));
      update(digest, checkedLot.sourceFillId());
    }
    byte[] encoded = digest.digest();
    StringBuilder result = new StringBuilder(encoded.length * 2);
    for (byte value : encoded) {
      result.append(Character.forDigit((value >>> 4) & 0x0f, 16));
      result.append(Character.forDigit(value & 0x0f, 16));
    }
    return result.toString();
  }

  /**
   * 返回已存储的批次载荷哈希是否与完整提供的载荷匹配。
   *
   * @param storedHash 已存储的小写 SHA-256 载荷哈希
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param version 非负的已提交批次版本
   * @param lots 完整的已提交批次列表
   * @return 当已存储哈希与重新计算的哈希匹配时为 {@code true}
   * @throws NullPointerException 如果 {@code storedHash}、{@code accountId} 或 {@code lots} 为 {@code
   *     null}
   * @throws IllegalArgumentException 如果 {@code storedHash} 不是 SHA-256 哈希或 {@code version} 为负数
   */
  public static boolean matches(
      String storedHash, String accountId, long version, List<PositionLotV1> lots) {
    String checkedStoredHash = AccountContractText.requireSha256(storedHash, "storedHash");
    return checkedStoredHash.equals(recompute(accountId, version, lots));
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }
}
