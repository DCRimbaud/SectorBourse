/*
 * 职责：把 UI 的基金申赎、撤单和结算预检转换为 ABI30 基金命令。
 * 边界：只调用插件组合根的静态窄入口；不持有 native handle，不提交账本，不修改余额。
 * 失败语义：没有 runtime、响应损坏或命令拒绝均返回显式 UI 结果；结算只准备 intent。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Optional;
import org.json.JSONException;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;

/** 基金 UI 与组合根之间的窄命令适配器。 */
final class StarsectorFundCommandAdapter {
  private static final String PLAYER_REQUEST_PREFIX = "fund-ui-";

  StarsectorFundCommandAdapter() {}

  /** 提交申购。金额使用 Money 最小单位。 */
  Optional<FundCommandResultUiV1> subscribe(
      String fundId, long amountMinorUnits, long authoritySequence) {
    return map(
        SectorBourseModPlugin.submitFundSubscription(
            requireText(fundId, "fundId"),
            StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
            PLAYER_REQUEST_PREFIX + authoritySequence + "-subscribe-" + amountMinorUnits,
            amountMinorUnits),
        authoritySequence);
  }

  /** 提交赎回。数量是基金份额。 */
  Optional<FundCommandResultUiV1> redeem(String fundId, long units, long authoritySequence) {
    return map(
        SectorBourseModPlugin.submitFundRedemption(
            requireText(fundId, "fundId"),
            StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
            PLAYER_REQUEST_PREFIX + authoritySequence + "-redeem-" + units,
            units),
        authoritySequence);
  }

  /** 撤销尚未进入不可撤状态的基金订单。 */
  Optional<FundCommandResultUiV1> cancel(String orderId, long authoritySequence) {
    return map(
        SectorBourseModPlugin.cancelFundOrder(requireText(orderId, "orderId"), "PLAYER_CANCELLED"),
        authoritySequence);
  }

  /**
   * 准备结算 intent；不会调用 MARK_SETTLED，也不会把订单显示为已结算。
   *
   * <p>当前账本适配层没有基金 intent 的原子提交入口，因此该结果只能作为待接通的结算预检。
   */
  Optional<FundCommandResultUiV1> prepareSettlement(String orderId, long authoritySequence) {
    return map(
        SectorBourseModPlugin.prepareFundSettlement(requireText(orderId, "orderId")),
        authoritySequence);
  }

  private Optional<FundCommandResultUiV1> map(
      Optional<LiveRuntimeClientV1.FundCommandResultV1> nativeResult, long authoritySequence) {
    if (!nativeResult.isPresent()) {
      return Optional.of(
          FundCommandResultUiV1.unavailable(authoritySequence, "SXB-UI-FUND-RUNTIME-UNAVAILABLE"));
    }
    return Optional.of(map(nativeResult.get()));
  }

  private FundCommandResultUiV1 map(LiveRuntimeClientV1.FundCommandResultV1 source) {
    return mapResult(source.resultJson(), source.observation().sequence(), source.status());
  }

  static FundCommandResultUiV1 mapResult(
      String resultJson,
      long authoritySequence,
      LiveRuntimeClientV1.MutationStatusV1 mutationStatus) {
    try {
      JSONObject result = new JSONObject(resultJson);
      Optional<FundUiProvider.FundOrderUiV1> order =
          result.has("order")
              ? Optional.of(StarsectorFundUiProvider.mapOrder(result.getJSONObject("order")))
              : Optional.empty();
      Optional<FundCommandResultUiV1.SettlementIntentUiV1> intent =
          result.has("intentId")
              ? Optional.of(
                  new FundCommandResultUiV1.SettlementIntentUiV1(
                      result.getString("orderId"),
                      result.getString("fundId"),
                      result.getLong("cashDeltaMinorUnits"),
                      result.getLong("unitDelta")))
              : Optional.empty();
      String reasonCode = order.map(FundUiProvider.FundOrderUiV1::reasonCode).orElse("");
      if (mutationStatus == LiveRuntimeClientV1.MutationStatusV1.UNCHANGED
          || mutationStatus == LiveRuntimeClientV1.MutationStatusV1.REPLAYED) {
        return FundCommandResultUiV1.unchanged(authoritySequence, order, intent, reasonCode);
      }
      return FundCommandResultUiV1.applied(authoritySequence, order, intent, reasonCode);
    } catch (JSONException | IllegalArgumentException failure) {
      return FundCommandResultUiV1.unavailable(authoritySequence, "SXB-UI-FUND-RESULT-INVALID");
    }
  }

  private static String requireText(String value, String name) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalArgumentException(name + " must not be empty");
    }
    return value.trim();
  }
}
