// 多品种行情运行时的不可变配置 DTO；字段校验与带版本 configurationHash 由 Rust ABI156 单源计算。
// maximumInstrumentCount 为 0 表示不限制合格公司/市场数量；正数是显式配置的市场范围偏好。

package org.sectorbourse.contracts.runtime;

import java.util.Objects;

/** 多品种行情运行时的不可变配置契约。 */
public final class MarketRuntimeConfigurationV1 {
  /** 当前配置模式版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 默认市场范围偏好；0 表示返回全部合格公司，没有固定业务容量上限。 */
  public static final long DEFAULT_MAXIMUM_INSTRUMENT_COUNT = 100L;

  private final String primaryInstrumentId;
  private final boolean multiInstrumentEnabled;
  private final long maximumInstrumentCount;
  private final boolean synchronizedClockRequired;
  private final boolean dynamicInstrumentRegistrationEnabled;
  private final String configurationHash;

  /**
   * 创建一个经过校验的行情运行时配置。
   *
   * @param primaryInstrumentId 显式的主行情品种
   * @param multiInstrumentEnabled 多行情通道的总开关
   * @param maximumInstrumentCount 0 表示全部合格公司；正数为显式市场范围配置
   * @param synchronizedClockRequired 所有通道是否必须共享日与tick
   * @param dynamicInstrumentRegistrationEnabled 保留的动态注册开关
   * @throws NullPointerException 如果主品种为 {@code null}
   * @throws IllegalArgumentException 如果品种标识或数值范围无效
   */
  public MarketRuntimeConfigurationV1(
      String primaryInstrumentId,
      boolean multiInstrumentEnabled,
      long maximumInstrumentCount,
      boolean synchronizedClockRequired,
      boolean dynamicInstrumentRegistrationEnabled) {
    this.primaryInstrumentId = Objects.requireNonNull(primaryInstrumentId, "primaryInstrumentId");
    this.multiInstrumentEnabled = multiInstrumentEnabled;
    this.maximumInstrumentCount = maximumInstrumentCount;
    this.synchronizedClockRequired = synchronizedClockRequired;
    this.dynamicInstrumentRegistrationEnabled = dynamicInstrumentRegistrationEnabled;
    this.configurationHash =
        RuntimeContractProtocolV1.marketRuntimeConfigurationHash(
            this.primaryInstrumentId,
            multiInstrumentEnabled,
            maximumInstrumentCount,
            synchronizedClockRequired,
            dynamicInstrumentRegistrationEnabled);
  }

  /**
   * 为显式主品种创建当前默认配置。
   *
   * @param primaryInstrumentId 显式的主行情品种
   * @return 使用默认市场范围偏好的同步、非动态配置
   */
  public static MarketRuntimeConfigurationV1 defaults(String primaryInstrumentId) {
    return new MarketRuntimeConfigurationV1(
        primaryInstrumentId, true, DEFAULT_MAXIMUM_INSTRUMENT_COUNT, true, false);
  }

  /**
   * 返回显式的主行情品种。
   *
   * @return 可见ASCII的主品种标识
   */
  public String primaryInstrumentId() {
    return primaryInstrumentId;
  }

  /**
   * 返回是否启用多行情通道。
   *
   * @return 多品种总开关
   */
  public boolean multiInstrumentEnabled() {
    return multiInstrumentEnabled;
  }

  /**
   * 返回配置的市场范围；0 表示全部合格公司。
   *
   * @return 0 或正数市场范围配置
   */
  public long maximumInstrumentCount() {
    return maximumInstrumentCount;
  }

  /**
   * 返回所有已配置通道是否必须共享日与tick。
   *
   * @return 同步时钟要求
   */
  public boolean synchronizedClockRequired() {
    return synchronizedClockRequired;
  }

  /**
   * 返回保留的动态品种注册开关。
   *
   * @return 是否启用未来的动态注册
   */
  public boolean dynamicInstrumentRegistrationEnabled() {
    return dynamicInstrumentRegistrationEnabled;
  }

  /**
   * 返回稳定的带版本配置摘要。
   *
   * @return 小写SHA-256摘要
   */
  public String configurationHash() {
    return configurationHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MarketRuntimeConfigurationV1)) {
      return false;
    }
    MarketRuntimeConfigurationV1 that = (MarketRuntimeConfigurationV1) other;
    return multiInstrumentEnabled == that.multiInstrumentEnabled
        && maximumInstrumentCount == that.maximumInstrumentCount
        && synchronizedClockRequired == that.synchronizedClockRequired
        && dynamicInstrumentRegistrationEnabled == that.dynamicInstrumentRegistrationEnabled
        && primaryInstrumentId.equals(that.primaryInstrumentId)
        && configurationHash.equals(that.configurationHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        primaryInstrumentId,
        multiInstrumentEnabled,
        maximumInstrumentCount,
        synchronizedClockRequired,
        dynamicInstrumentRegistrationEnabled,
        configurationHash);
  }
}
