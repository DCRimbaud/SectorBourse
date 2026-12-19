// 观测尝试标识：在可见 ASCII 账户/订单/尝试 id 与持久化键格式间编解码。
// 不变量：编码形如 obs1|账户|订单|尝试，'|' 与 '%' 经转义保证往返一致。
// 失败条件：段数不符、转义截断或非法、标识为空超长时抛异常。

package org.sectorbourse.contracts.order;

import java.util.Objects;

/** 一次已提交观测尝试的不可变可见 ASCII 标识。 */
public final class OrderObservationKeyV1 {
  private static final String PREFIX = "obs1";
  private static final char DELIMITER = '|';

  private final String encoded;
  private final String accountId;
  private final String orderId;
  private final String attemptId;

  private OrderObservationKeyV1(
      String encoded, String accountId, String orderId, String attemptId) {
    this.encoded = encoded;
    this.accountId = accountId;
    this.orderId = orderId;
    this.attemptId = attemptId;
  }

  /**
   * 将一个观测标识编码为持久化键格式。
   *
   * @param accountId 可见 ASCII 账户标识
   * @param orderId 可见 ASCII 订单标识
   * @param attemptId 可见 ASCII 观测尝试标识
   * @return 稳定的可见 ASCII 键
   * @throws IllegalArgumentException 如果标识为空或超出可见 ASCII 范围
   */
  public static String encode(String accountId, String orderId, String attemptId) {
    String account = OrderContractText.requireIdentifier(accountId, "accountId", 64);
    String order = OrderContractText.requireIdentifier(orderId, "orderId", 128);
    String attempt = OrderContractText.requireIdentifier(attemptId, "attemptId", 128);
    return PREFIX
        + DELIMITER
        + escape(account)
        + DELIMITER
        + escape(order)
        + DELIMITER
        + escape(attempt);
  }

  /**
   * 解码一个持久化的观测标识。
   *
   * @param value 稳定的已编码键
   * @return 不可变的已解析标识
   * @throws IllegalArgumentException 如果键格式错误或使用了已废弃的 NUL 格式
   */
  public static OrderObservationKeyV1 parse(String value) {
    Objects.requireNonNull(value, "value");
    String[] parts = value.split("\\|", -1);
    if (parts.length != 4 || !PREFIX.equals(parts[0])) {
      throw new IllegalArgumentException("observation key is not canonical");
    }
    String account = decode(parts[1], "accountId", 64);
    String order = decode(parts[2], "orderId", 128);
    String attempt = decode(parts[3], "attemptId", 128);
    return new OrderObservationKeyV1(value, account, order, attempt);
  }

  /**
   * 返回快照所使用的确切编码形式。
   *
   * @return 已编码的可见 ASCII 键
   */
  public String encoded() {
    return encoded;
  }

  /**
   * 返回账户标识。
   *
   * @return 账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回订单标识。
   *
   * @return 订单标识
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回观测尝试标识。
   *
   * @return 尝试标识
   */
  public String attemptId() {
    return attemptId;
  }

  private static String escape(String value) {
    StringBuilder result = new StringBuilder(value.length() + 8);
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character == '%') {
        result.append("%25");
      } else if (character == DELIMITER) {
        result.append("%7C");
      } else {
        result.append(character);
      }
    }
    return result.toString();
  }

  private static String decode(String value, String label, int maximumLength) {
    StringBuilder result = new StringBuilder(value.length());
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character != '%') {
        result.append(character);
        continue;
      }
      if (index + 2 >= value.length()) {
        throw new IllegalArgumentException("observation key has truncated escape");
      }
      String escape = value.substring(index, index + 3);
      if ("%25".equals(escape)) {
        result.append('%');
      } else if ("%7C".equals(escape)) {
        result.append('|');
      } else {
        throw new IllegalArgumentException("observation key has invalid escape");
      }
      index += 2;
    }
    return OrderContractText.requireIdentifier(result.toString(), label, maximumLength);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OrderObservationKeyV1)) {
      return false;
    }
    OrderObservationKeyV1 that = (OrderObservationKeyV1) other;
    return encoded.equals(that.encoded)
        && accountId.equals(that.accountId)
        && orderId.equals(that.orderId)
        && attemptId.equals(that.attemptId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(encoded, accountId, orderId, attemptId);
  }
}
