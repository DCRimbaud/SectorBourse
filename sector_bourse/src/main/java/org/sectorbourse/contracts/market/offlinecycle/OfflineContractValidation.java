// Stage 2B 离线输入与命令契约的共享本地校验工具类，禁止实例化。
// 校验模式版本与规范编码版本、稳定 ID 与十位数字 generationId 的正则、非负数值。
// requirePreviousRootReference 强制序列号 -1 时前根哈希必须为空，非负时必须存在，保证根链不变量。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;
import org.sectorbourse.contracts.market.MarketSchemaVersions;

/** 不可变的 Stage 2B 输入与命令契约的共享本地校验规则。 */
final class OfflineContractValidation {
  private static final Pattern STABLE_ID = Pattern.compile("[a-z][a-z0-9_.:-]{0,95}");
  private static final Pattern GENERATION_ID = Pattern.compile("[0-9]{10}");

  /** 防止实例化。 */
  private OfflineContractValidation() {}

  static void requireVersions(int schemaVersion, int canonicalEncodingVersion) {
    if (schemaVersion != MarketSchemaVersions.SCHEMA_VERSION) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    if (canonicalEncodingVersion != MarketSchemaVersions.CANONICAL_ENCODING_VERSION) {
      throw new IllegalArgumentException("canonicalEncodingVersion must be 1");
    }
  }

  static String requireStableId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!STABLE_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a canonical generic stable ID");
    }
    return value;
  }

  static String requireGenerationId(String value, String label) {
    Objects.requireNonNull(value, label);
    if (!GENERATION_ID.matcher(value).matches()) {
      throw new IllegalArgumentException(label + " must be a ten-digit generation ID");
    }
    return value;
  }

  static void requireNonNegative(long value, String label) {
    if (value < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
  }

  static Optional<HashRefV1> requireOptionalNonGenesisHash(
      Optional<HashRefV1> value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isPresent()) {
      new NonGenesisHashRefV1(value.get().value());
    }
    return value;
  }

  static Optional<NonGenesisHashRefV1> requireOptionalNonGenesisHashRef(
      Optional<NonGenesisHashRefV1> value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isPresent()) {
      Objects.requireNonNull(value.get(), label + " value");
    }
    return value;
  }

  static OptionalLong requireOptionalLongNonNegative(OptionalLong value, String label) {
    Objects.requireNonNull(value, label);
    if (value.isPresent() && value.getAsLong() < 0L) {
      throw new IllegalArgumentException(label + " must be non-negative when present");
    }
    return value;
  }

  static void requirePreviousRootReference(
      long previousRootSequence, Optional<HashRefV1> previousRootHash, String label) {
    if (previousRootSequence < -1L) {
      throw new IllegalArgumentException(label + " must be -1 or non-negative");
    }
    Optional<HashRefV1> checked = requireOptionalNonGenesisHash(previousRootHash, label + "Hash");
    if (previousRootSequence == -1L && checked.isPresent()) {
      throw new IllegalArgumentException(label + "Hash must be empty for sequence -1");
    }
    if (previousRootSequence >= 0L && !checked.isPresent()) {
      throw new IllegalArgumentException(label + "Hash must be present after sequence -1");
    }
  }
}
