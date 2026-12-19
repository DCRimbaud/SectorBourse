// 定宽十进制 generation 标识，规范表示恰好十个 ASCII 数字，前导零是键与排序契约的一部分。
// 提供 of(long) 补零构造、next() 递增（超出 9999999999 时报溢出）与按数值的 compareTo。
// 任何去除前导零的解析都会破坏排序与键一致性，属契约违规。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;

/**
 * 定宽十进制 generation 标识。
 *
 * <p>规范表示恰好为十个 ASCII 十进制数字。前导零是持久化键与排序契约的一部分；调用方不得通过去除前导零来解析 generation。
 * 持久化键与排序契约的一部分；调用方不得通过去除前导零来解析 generation。
 */
public final class GenerationId implements Comparable<GenerationId> {
  /** 所需的十进制数字位数。 */
  public static final int WIDTH = 10;

  /** {@link #WIDTH} 位数字可表示的最大值。 */
  public static final long MAX_VALUE = 9999999999L;

  /** 规范的定宽十进制值。 */
  private final String value;

  /**
   * 创建一个经过校验的定宽 generation 标识。
   *
   * @param value 恰好十个 ASCII 十进制数字
   * @throws NullPointerException 如果 {@code value} 为 {@code null}
   * @throws IllegalArgumentException 如果宽度、数字或前导零形式无效
   */
  public GenerationId(String value) {
    Objects.requireNonNull(value, "value");
    if (value.length() != WIDTH) {
      throw new IllegalArgumentException("generation id must contain exactly ten digits");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < '0' || character > '9') {
        throw new IllegalArgumentException("generation id must contain only ASCII digits");
      }
    }
    this.value = value;
  }

  /**
   * 从非负数值创建定宽标识。
   *
   * @param numericValue 从零到 {@link #MAX_VALUE} 的值
   * @return 规范的定宽标识
   * @throws IllegalArgumentException 如果值超出支持的范围
   */
  public static GenerationId of(long numericValue) {
    if (numericValue < 0L || numericValue > MAX_VALUE) {
      throw new IllegalArgumentException("generation value is outside ten-digit range");
    }
    String decimal = Long.toString(numericValue);
    StringBuilder padded = new StringBuilder(WIDTH);
    for (int index = decimal.length(); index < WIDTH; index++) {
      padded.append('0');
    }
    padded.append(decimal);
    return new GenerationId(padded.toString());
  }

  /**
   * 返回规范的定宽值。
   *
   * @return 十个 ASCII 十进制数字
   */
  public String value() {
    return value;
  }

  /**
   * 以数值形式返回 generation。
   *
   * @return 非负数值 generation
   */
  public long numericValue() {
    return Long.parseLong(value);
  }

  /**
   * 返回下一个 generation。
   *
   * @return 递增后的定宽标识
   * @throws IllegalArgumentException 如果不存在更大的十位数字标识
   */
  public GenerationId next() {
    long numericValue = numericValue();
    if (numericValue >= MAX_VALUE) {
      throw new IllegalArgumentException("generation id overflow");
    }
    return of(numericValue + 1L);
  }

  /**
   * 按数值比较 generation 顺序。
   *
   * @param other 要比较的标识
   * @return 按数值顺序返回负数、零或正数
   * @throws NullPointerException 如果 {@code other} 为 {@code null}
   */
  @Override
  public int compareTo(GenerationId other) {
    Objects.requireNonNull(other, "other");
    return Long.compare(numericValue(), other.numericValue());
  }

  /**
   * 比较规范值。
   *
   * @param other 候选对象
   * @return 当两个标识包含相同数字时返回 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof GenerationId)) {
      return false;
    }
    GenerationId that = (GenerationId) other;
    return value.equals(that.value);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希。
   *
   * @return 规范值哈希
   */
  @Override
  public int hashCode() {
    return value.hashCode();
  }

  /**
   * 返回规范的定宽值。
   *
   * @return 十个 ASCII 十进制数字
   */
  @Override
  public String toString() {
    return value;
  }
}
