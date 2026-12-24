/*
 * 职责：把宿主原始市场观察编码为 ABI138 生成 typed 请求，并把生成结果映射为不可变分类批次。
 * 边界：只复制强类型字段；收入/维护费选择、分摊、商品回退、行业类型、规则分类与哈希全部由 Rust 持有。
 * 失败语义：传输拒绝、响应缺失或 Rust 哈希漂移均 fail closed，不保留 Java 本地分类回退。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.util.List;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedCallV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationBatchV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.SxbEconomyObservationAssemblyMarketRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyRequestV1KindV1;
import sxb.protocol.SxbOp138AssembleEconomyObservationRequestV1T;
import sxb.protocol.SxbOp138AssembleEconomyObservationResultV1T;

/** 经济市场观察分类的 Starsector Rust ABI138 端口。 */
public final class StarsectorEconomyClassifierAdapter {
  /** 生产单例。 */
  public static final StarsectorEconomyClassifierAdapter INSTANCE =
      new StarsectorEconomyClassifierAdapter(LiveRuntimeTypedCallV1.nativeCall());

  private final LiveRuntimeTypedCallV1 typedCall;

  /** 使用生产 typed JNI 端口创建适配器。 */
  public StarsectorEconomyClassifierAdapter() {
    this(LiveRuntimeTypedCallV1.nativeCall());
  }

  StarsectorEconomyClassifierAdapter(LiveRuntimeTypedCallV1 typedCall) {
    this.typedCall = Objects.requireNonNull(typedCall, "typedCall");
  }

  /** 将原始市场观察交给 Rust 完整分类流水线并返回规范分类批次。 */
  public EconomySectorClassificationBatchV1 classify(List<GameMarketObservation> markets) {
    Objects.requireNonNull(markets, "markets");
    SxbEconomyObservationAssemblyMarketRequestV1T[] encoded =
        new SxbEconomyObservationAssemblyMarketRequestV1T[markets.size()];
    for (int index = 0; index < markets.size(); index++) {
      encoded[index] =
          StarsectorEconomyTypedWireV1.toClassificationMarket(
              Objects.requireNonNull(markets.get(index), "market"));
    }
    SxbOp138AssembleEconomyObservationRequestV1T request =
        new SxbOp138AssembleEconomyObservationRequestV1T();
    request.setTag(SxbEconomyObservationAssemblyRequestV1KindV1.ClassifyMarkets);
    request.setClassifyMarketsMarkets(encoded);
    try {
      SxbOp138AssembleEconomyObservationResultV1T result =
          GeneratedLiveOperationBindingsV1.requireResultOp138(
              typedCall.invoke(
                  LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION,
                  request,
                  LiveRuntimeOperationContextV1.Origin.OBSERVER,
                  "abi138-classify"));
      if (result.getClassification() == null || result.getCompanyDayObservation() != null) {
        throw new IllegalStateException("economy observation classification payload is invalid");
      }
      return StarsectorEconomyTypedWireV1.fromClassificationView(result.getClassification());
    } catch (LiveRuntimeClientException failure) {
      throw translate(failure);
    }
  }

  static RuntimeException translate(LiveRuntimeClientException failure) {
    String diagnostic = Objects.requireNonNull(failure, "failure").diagnosticCode();
    if (diagnostic.endsWith("-OVERFLOW")) {
      return new ArithmeticException(diagnostic);
    }
    return new IllegalArgumentException(diagnostic, failure);
  }
}
