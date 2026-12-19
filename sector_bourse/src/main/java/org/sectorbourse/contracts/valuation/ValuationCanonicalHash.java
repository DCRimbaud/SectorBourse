// 估值合约的包级私有规范化哈希编码器，为输入、策略、组件、候选与批次生成 SHA-256 指纹。
// 编码契约：每段数据前置 4 字节大端长度，可选值以 some/none 标记区分，杜绝字段拼接歧义；
// 各哈希以带模式版本号的域分隔字符串开头，任何编码变更必须同步提升版本常量，
// 否则跨节点审计比对将失败；SHA-256 不可用时以 IllegalStateException 快速失败。

package org.sectorbourse.contracts.valuation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.contracts.market.RatePpm;

/** 估值合约的包级私有规范哈希编码器。 */
final class ValuationCanonicalHash {
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private ValuationCanonicalHash() {}

  static String relativeInput(RelativeValuationInputV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_RELATIVE_VALUATION_INPUT_V1");
    updateOptionalRate(digest, value.sectorTrailingPe());
    update(digest, Integer.toString(value.sectorSampleCount()));
    updateOptionalRate(digest, value.indexTrailingPe());
    update(digest, Integer.toString(value.indexSampleCount()));
    return finish(digest);
  }

  static String input(EquityValuationInputV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_VALUATION_INPUT_V1");
    update(digest, value.projection().projectionHash());
    update(digest, value.lifecycle().stateHash());
    update(digest, Long.toString(value.sharesOutstandingUnits()));
    updateOptionalLong(digest, value.totalAssetsMinorUnits());
    updateOptionalLong(digest, value.totalLiabilitiesMinorUnits());
    if (value.relativeContext().isPresent()) {
      update(digest, "relative");
      update(digest, value.relativeContext().get().relativeInputHash());
    } else {
      update(digest, "no-relative");
    }
    return finish(digest);
  }

  static String policy(EquityValuationPolicyV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_VALUATION_POLICY_V1");
    update(digest, Integer.toString(EquityValuationPolicyV1.SCHEMA_VERSION));
    update(digest, Integer.toString(EquityValuationPolicyV1.CANONICAL_ENCODING_VERSION));
    update(digest, value.policyVersion());
    if (value.earnings().isPresent()) {
      EquityValuationPolicyV1.EarningsPolicy earnings = value.earnings().get();
      update(digest, "earnings");
      update(digest, Long.toString(earnings.baseMultiple().ppm()));
      update(digest, Long.toString(earnings.minimumMultiple().ppm()));
      update(digest, Long.toString(earnings.maximumMultiple().ppm()));
      update(digest, Long.toString(earnings.rangeHalfWidth().ppm()));
      update(digest, Long.toString(earnings.weight().ppm()));
      update(digest, Integer.toString(earnings.annualizationMonths()));
    } else {
      update(digest, "no-earnings");
    }
    if (value.revenue().isPresent()) {
      EquityValuationPolicyV1.RevenuePolicy revenue = value.revenue().get();
      update(digest, "revenue");
      update(digest, Long.toString(revenue.baseMultiple().ppm()));
      update(digest, Long.toString(revenue.rangeHalfWidth().ppm()));
      update(digest, Long.toString(revenue.weight().ppm()));
    } else {
      update(digest, "no-revenue");
    }
    if (value.bookValue().isPresent()) {
      EquityValuationPolicyV1.BookValuePolicy book = value.bookValue().get();
      update(digest, "book");
      update(digest, Long.toString(book.baseMultiple().ppm()));
      update(digest, Long.toString(book.rangeHalfWidth().ppm()));
      update(digest, Long.toString(book.weight().ppm()));
    } else {
      update(digest, "no-book");
    }
    EquityValuationPolicyV1.RelativePolicy relative = value.relative();
    update(digest, Long.toString(relative.sectorWeight().ppm()));
    update(digest, Long.toString(relative.indexWeight().ppm()));
    update(digest, Integer.toString(relative.minimumSectorSamples()));
    update(digest, Integer.toString(relative.minimumIndexSamples()));
    EquityValuationPolicyV1.LifecycleGate lifecycle = value.lifecycle();
    update(digest, Boolean.toString(lifecycle.requireListed()));
    update(digest, Boolean.toString(lifecycle.requireActiveInstrument()));
    update(digest, Boolean.toString(lifecycle.requirePresentMarket()));
    update(digest, Boolean.toString(lifecycle.requireValidObservation()));
    update(digest, Boolean.toString(lifecycle.requireMatureHistory()));
    update(digest, Boolean.toString(lifecycle.rejectOwnershipReview()));
    update(digest, Boolean.toString(lifecycle.requireNoBlockers()));
    EquityValuationPolicyV1.ConfidencePolicy confidence = value.confidence();
    update(digest, Long.toString(confidence.baseConfidence().ppm()));
    update(digest, Long.toString(confidence.degradedDataPenalty().ppm()));
    update(digest, Long.toString(confidence.lifecyclePenalty().ppm()));
    update(digest, Long.toString(confidence.disruptionPenalty().ppm()));
    update(digest, Long.toString(confidence.minimumQuoteConfidence().ppm()));
    update(digest, Long.toString(confidence.highQualityThreshold().ppm()));
    update(digest, Long.toString(confidence.mediumQualityThreshold().ppm()));
    return finish(digest);
  }

  static String component(ValuationComponentV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_VALUATION_COMPONENT_V1");
    update(digest, value.kind().name());
    update(digest, Long.toString(value.configuredWeight().ppm()));
    update(digest, Long.toString(value.normalizedWeight().ppm()));
    update(digest, Long.toString(value.appliedMultiple().ppm()));
    update(digest, Long.toString(value.valueRange().low().raw()));
    update(digest, Long.toString(value.valueRange().base().raw()));
    update(digest, Long.toString(value.valueRange().high().raw()));
    return finish(digest);
  }

  static String candidate(EquityValuationCandidateV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_VALUATION_CANDIDATE_V1");
    update(digest, Integer.toString(value.schemaVersion()));
    update(digest, Integer.toString(value.canonicalEncodingVersion()));
    update(digest, value.companyId());
    update(digest, Long.toString(value.generation()));
    update(digest, value.instrumentId());
    update(digest, value.inputHash());
    update(digest, value.projectionHash());
    update(digest, value.lifecycleStateHash());
    update(digest, value.policyHash());
    update(digest, value.status().name());
    update(digest, value.quality().name());
    update(digest, Long.toString(value.confidence().ppm()));
    if (value.fairValueRange().isPresent()) {
      update(digest, "range");
      update(digest, Long.toString(value.fairValueRange().get().low().raw()));
      update(digest, Long.toString(value.fairValueRange().get().base().raw()));
      update(digest, Long.toString(value.fairValueRange().get().high().raw()));
    } else {
      update(digest, "no-range");
    }
    if (value.markPrice().isPresent()) {
      update(digest, "mark");
      update(digest, Long.toString(value.markPrice().get().raw()));
    } else {
      update(digest, "no-mark");
    }
    update(digest, Integer.toString(value.components().size()));
    for (ValuationComponentV1 component : value.components()) {
      update(digest, component.componentHash());
    }
    update(digest, Integer.toString(value.reasonCodes().size()));
    for (ValuationReasonCodeV1 reason : value.reasonCodes()) {
      update(digest, reason.name());
    }
    return finish(digest);
  }

  static String batch(EquityValuationBatchV1 value) {
    MessageDigest digest = digest();
    update(digest, "SXB_EQUITY_VALUATION_BATCH_V1");
    update(digest, value.policyHash());
    update(digest, Integer.toString(value.size()));
    for (EquityValuationCandidateV1 candidate : value.candidates()) {
      update(digest, candidate.candidateHash());
    }
    return finish(digest);
  }

  private static void updateOptionalRate(MessageDigest digest, Optional<RatePpm> value) {
    if (value.isPresent()) {
      update(digest, "some");
      update(digest, Long.toString(value.get().ppm()));
    } else {
      update(digest, "none");
    }
  }

  private static void updateOptionalLong(MessageDigest digest, OptionalLong value) {
    if (value.isPresent()) {
      update(digest, "some");
      update(digest, Long.toString(value.getAsLong()));
    } else {
      update(digest, "none");
    }
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable", exception);
    }
  }

  private static void update(MessageDigest digest, String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    digest.update((byte) (bytes.length >>> 24));
    digest.update((byte) (bytes.length >>> 16));
    digest.update((byte) (bytes.length >>> 8));
    digest.update((byte) bytes.length);
    digest.update(bytes);
  }

  private static String finish(MessageDigest digest) {
    byte[] encoded = digest.digest();
    char[] output = new char[encoded.length * 2];
    for (int index = 0; index < encoded.length; index++) {
      int value = encoded[index] & 0xff;
      output[index * 2] = HEX[value >>> 4];
      output[index * 2 + 1] = HEX[value & 0x0f];
    }
    return new String(output);
  }
}
