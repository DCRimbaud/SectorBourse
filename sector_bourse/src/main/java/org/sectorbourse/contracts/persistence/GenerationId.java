/*
 * 职责：承载 Rust ABI155 已解析、格式化并校验范围的十位十进制 generation 标识 DTO。
 * 边界：宽度、前导零、数值/排序与递增溢出规则全部由 Rust `sxb-types` 单源完成。
 */
package org.sectorbourse.contracts.persistence;

import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractGenerationIdRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 定宽十进制 generation 标识。 */
public final class GenerationId implements Comparable<GenerationId> {
  /** 所需的十进制数字位数。 */
  public static final int WIDTH = 10;

  /** {@link #WIDTH} 位数字可表示的最大值。 */
  public static final long MAX_VALUE = 9999999999L;

  private final String value;
  private final long numericValue;

  /** 创建一个经 Rust 校验的定宽 generation 标识。 */
  public GenerationId(String value) {
    this(project("PARSE", Objects.requireNonNull(value, "value"), 0L, ""));
  }

  private GenerationId(SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T source) {
    this.value = Objects.requireNonNull(source.getValue(), "value");
    this.numericValue = source.getNumericValue();
  }

  /** 从非负数值创建定宽标识。 */
  public static GenerationId of(long numericValue) {
    return new GenerationId(project("FORMAT", "", numericValue, ""));
  }

  public String value() {
    return value;
  }

  public long numericValue() {
    return numericValue;
  }

  public GenerationId next() {
    return new GenerationId(project("NEXT", value, 0L, ""));
  }

  @Override
  public int compareTo(GenerationId other) {
    Objects.requireNonNull(other, "other");
    return project("COMPARE", value, 0L, other.value).getComparison();
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof GenerationId && value.equals(((GenerationId) other).value);
  }

  @Override
  public int hashCode() {
    return value.hashCode();
  }

  @Override
  public String toString() {
    return value;
  }

  private static SxbCompanyEconomyEquityClosureContractGenerationIdResultV1T project(
      String operation, String value, long numericValue, String otherValue) {
    SxbCompanyEconomyEquityClosureContractGenerationIdRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractGenerationIdRequestV1T();
    payload.setOperation(operation);
    payload.setValue(value);
    payload.setNumericValue(numericValue);
    payload.setOtherValue(otherValue);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "GENERATION_ID");
    request.setGenerationId(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getGenerationId() == null) {
      throw new IllegalStateException("generation id projection is missing");
    }
    return result.getGenerationId();
  }
}
