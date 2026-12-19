// 静态工具类，重新计算 Stage 2B 命令请求键、载荷、业务输入键与六字段提交身份哈希。
// 仅暴露类型化派生入口，不暴露包私有规范编码器，也不允许对任意对象哈希。
// 版本、标识符、根围栏或哈希引用无效时抛出异常。

package org.sectorbourse.contracts.market.offlinecycle;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.HashRefV1;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier.NonGenesisHashRefV1;

/**
 * 重新计算严格定义的 Stage 2B 命令与提交身份哈希。
 *
 * <p>此 API 仅暴露类型化的请求键、载荷、open/tick 业务输入键以及六字段 {@code OFFLINE_MARKET_COMMIT_ID_V1} 的派生。它不暴露包私有的规范
 * 编码器，也不允许对任意对象进行哈希。
 */
public final class OfflineMarketDerivedHashVerifier {
  /** 禁止实例化。 */
  private OfflineMarketDerivedHashVerifier() {}

  /**
   * 重新计算一个离线市场请求键身份。
   *
   * @param schemaVersion 离线市场模式版本
   * @param canonicalEncodingVersion 规范编码版本
   * @param commandKind 命令种类
   * @param commandId 通用稳定命令标识符
   * @param generationId 精确的十位生成标识符
   * @param dayId 非负市场日标识符
   * @param eventTick 可选的非负事件 tick
   * @return 派生的非创世请求键哈希
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识符、日或 tick 无效
   */
  public static NonGenesisHashRefV1 recomputeRequestKeyHash(
      int schemaVersion,
      int canonicalEncodingVersion,
      OfflineMarketCommandKindV1 commandKind,
      String commandId,
      String generationId,
      long dayId,
      OptionalLong eventTick) {
    return OfflineCanonicalHash.requestKeyHash(
        schemaVersion,
        canonicalEncodingVersion,
        commandKind,
        commandId,
        generationId,
        dayId,
        eventTick);
  }

  /**
   * 重新计算一个离线市场命令载荷哈希。
   *
   * @param schemaVersion 离线市场模式版本
   * @param canonicalEncodingVersion 规范编码版本
   * @param commandKind 命令种类
   * @param inputHash 非创世命令输入哈希
   * @return 派生的非创世载荷哈希
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果版本或哈希引用无效
   */
  public static NonGenesisHashRefV1 recomputePayloadHash(
      int schemaVersion,
      int canonicalEncodingVersion,
      OfflineMarketCommandKindV1 commandKind,
      NonGenesisHashRefV1 inputHash) {
    return OfflineCanonicalHash.payloadHash(
        schemaVersion, canonicalEncodingVersion, commandKind, inputHash);
  }

  /**
   * 重新计算 open 日业务输入键。
   *
   * @param schemaVersion 离线市场模式版本
   * @param canonicalEncodingVersion 规范编码版本
   * @param instrumentId 规范标的标识符
   * @param dayId 非负市场日标识符
   * @param generationId 精确的十位生成标识符
   * @param participantSchemaVersion 参与者输入模式版本
   * @return 派生的非创世 open 业务输入键哈希
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识符、日或键作用域无效
   */
  public static NonGenesisHashRefV1 recomputeBusinessInputKeyHashOpen(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      String generationId,
      int participantSchemaVersion) {
    return OfflineCanonicalHash.openBusinessInputKeyHash(
        schemaVersion,
        canonicalEncodingVersion,
        Objects.requireNonNull(instrumentId, "instrumentId"),
        dayId,
        generationId,
        participantSchemaVersion);
  }

  /**
   * 重新计算 tick 业务输入键。
   *
   * @param schemaVersion 离线市场模式版本
   * @param canonicalEncodingVersion 规范编码版本
   * @param instrumentId 规范标的标识符
   * @param dayId 非负市场日标识符
   * @param tick 非负有序 tick
   * @param generationId 精确的十位生成标识符
   * @param participantSchemaVersion 参与者输入模式版本
   * @return 派生的非创世 tick 业务输入键哈希
   * @throws NullPointerException 如果必需的引用为 {@code null}
   * @throws IllegalArgumentException 如果版本、标识符、日、tick 或键作用域无效
   */
  public static NonGenesisHashRefV1 recomputeBusinessInputKeyHashTick(
      int schemaVersion,
      int canonicalEncodingVersion,
      String instrumentId,
      long dayId,
      long tick,
      String generationId,
      int participantSchemaVersion) {
    return OfflineCanonicalHash.tickBusinessInputKeyHash(
        schemaVersion,
        canonicalEncodingVersion,
        Objects.requireNonNull(instrumentId, "instrumentId"),
        dayId,
        tick,
        generationId,
        participantSchemaVersion);
  }

  /**
   * 根据精确的六字段前像重新计算一个离线市场提交身份。
   *
   * @param schemaVersion 离线市场模式版本
   * @param canonicalEncodingVersion 规范编码版本
   * @param requestKeyHash 非创世请求键承诺
   * @param payloadHash 非创世载荷承诺
   * @param expectedRootSequence 期望的根序列，首个根为 {@code -1}
   * @param expectedRootHash 可选的期望根哈希
   * @return 派生的非创世提交身份
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、根围栏或哈希引用无效
   */
  public static NonGenesisHashRefV1 recomputeCommitId(
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash) {
    return OfflineCanonicalHash.commitId(
        schemaVersion,
        canonicalEncodingVersion,
        requestKeyHash,
        payloadHash,
        expectedRootSequence,
        expectedRootHash);
  }

  /**
   * 将一个已存储的提交身份与精确的六字段派生进行校验。
   *
   * @param storedCommitId 待校验的已存储提交身份
   * @param schemaVersion 离线市场模式版本
   * @param canonicalEncodingVersion 规范编码版本
   * @param requestKeyHash 非创世请求键承诺
   * @param payloadHash 非创世载荷承诺
   * @param expectedRootSequence 期望的根序列，首个根为 {@code -1}
   * @param expectedRootHash 可选的期望根哈希
   * @return 仅当已存储身份等于重新计算的身份时为 {@code true}
   * @throws NullPointerException 如果必需的引用或可选容器为 {@code null}
   * @throws IllegalArgumentException 如果版本、根围栏或哈希引用无效
   */
  public static boolean matchesCommitId(
      NonGenesisHashRefV1 storedCommitId,
      int schemaVersion,
      int canonicalEncodingVersion,
      NonGenesisHashRefV1 requestKeyHash,
      NonGenesisHashRefV1 payloadHash,
      long expectedRootSequence,
      Optional<HashRefV1> expectedRootHash) {
    NonGenesisHashRefV1 checkedStored = Objects.requireNonNull(storedCommitId, "storedCommitId");
    NonGenesisHashRefV1 recomputed =
        recomputeCommitId(
            schemaVersion,
            canonicalEncodingVersion,
            requestKeyHash,
            payloadHash,
            expectedRootSequence,
            expectedRootHash);
    return checkedStored.value().equals(recomputed.value());
  }
}
