/*
 * 职责：把市场开日和离线重放的基本面锚收敛请求转发给无状态 Rust ABI。
 * 边界：只构造数值请求、严格解析版本化响应和映射正价格，不计算收敛公式。
 * 失败语义：输入或原生语义拒绝抛出 IllegalArgumentException；畸形协议拒绝为
 * IllegalStateException，禁止回退到 Java 算法。
 */
package org.sectorbourse.adapters.starsector.market;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.FundamentalPriceAnchorPortV1;
import org.sectorbourse.contracts.market.Price;

/** Starsector 宿主的基本面价格锚 Rust 端口。 */
public final class StarsectorFundamentalPriceAnchorPortV1 implements FundamentalPriceAnchorPortV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESULT_FIELDS =
      Collections.unmodifiableSet(
          new LinkedHashSet<String>(
              Arrays.asList(
                  "schemaVersion",
                  "status",
                  "priceRaw",
                  "appliedConvergencePpm",
                  "diagnosticCode")));

  private final UnaryOperator<String> nativeCall;

  /** 创建使用生产 JNI 边界的基本面锚端口。 */
  public StarsectorFundamentalPriceAnchorPortV1() {
    this(SectorBourseNativeBridge::convergeFundamentalPrice);
  }

  /**
   * 使用显式原生调用函数创建端口，供不加载 DLL 的协议测试使用。
   *
   * @param nativeCall 只接收严格请求 JSON 的无状态原生调用
   */
  StarsectorFundamentalPriceAnchorPortV1(UnaryOperator<String> nativeCall) {
    this.nativeCall = Objects.requireNonNull(nativeCall, "nativeCall");
  }

  @Override
  public Price convergeTowardAnchor(Price observedPrice, Price fundamentalPrice) {
    return invoke(observedPrice, fundamentalPrice, null);
  }

  @Override
  public Price converge(Price observedPrice, Price fundamentalPrice, long convergencePpm) {
    return invoke(observedPrice, fundamentalPrice, Long.valueOf(convergencePpm));
  }

  private Price invoke(Price observedPrice, Price fundamentalPrice, Long convergencePpm) {
    Objects.requireNonNull(observedPrice, "observedPrice");
    Objects.requireNonNull(fundamentalPrice, "fundamentalPrice");
    StringBuilder request =
        new StringBuilder(96)
            .append("{\"observedPriceRaw\":")
            .append(observedPrice.raw())
            .append(",\"fundamentalPriceRaw\":")
            .append(fundamentalPrice.raw());
    if (convergencePpm != null) {
      request.append(",\"convergencePpm\":").append(convergencePpm.longValue());
    }
    request.append('}');
    String response;
    try {
      response = nativeCall.apply(request.toString());
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("fundamental anchor native call failed", failure);
    }
    return parseResponse(response, convergencePpm);
  }

  static Price parseResponse(String response, Long expectedConvergencePpm) {
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("fundamental anchor response is not strict JSON", failure);
    }
    if (!root.keySet().equals(RESULT_FIELDS)) {
      throw new IllegalStateException("fundamental anchor response fields are not canonical");
    }
    if (!(root.get("schemaVersion") instanceof Long)
        || ((Long) root.get("schemaVersion")).longValue() != SCHEMA_VERSION) {
      throw new IllegalStateException("fundamental anchor response schema is unsupported");
    }
    Object status = root.get("status");
    if ("CONVERGED".equals(status)) {
      Object priceRaw = root.get("priceRaw");
      Object convergence = root.get("appliedConvergencePpm");
      if (!(priceRaw instanceof Long)
          || !(convergence instanceof Long)
          || ((Long) convergence).longValue() <= 0L
          || ((Long) convergence).longValue() > 1_000_000L
          || (expectedConvergencePpm != null
              && ((Long) convergence).longValue() != expectedConvergencePpm.longValue())
          || root.get("diagnosticCode") != null) {
        throw new IllegalStateException("fundamental anchor success payload is inconsistent");
      }
      return Price.ofRaw(((Long) priceRaw).longValue());
    }
    if ("INVALID_INPUT".equals(status)) {
      Object diagnostic = root.get("diagnosticCode");
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).isEmpty()
          || root.get("priceRaw") != null
          || root.get("appliedConvergencePpm") != null) {
        throw new IllegalStateException("fundamental anchor failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    throw new IllegalStateException("fundamental anchor response status is unknown");
  }
}
