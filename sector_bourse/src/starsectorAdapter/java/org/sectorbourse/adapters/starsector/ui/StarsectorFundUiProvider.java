/*
 * 职责：把 SectorBourseModPlugin.fundView 的 canonical JSON 映射为 UI 基金窄视图。
 * 输入/输出：活动 Rust 基金视图 JSON 输出定义、订单、生命周期和权威 NAV UI 数据。
 * 边界：只读调用插件静态读取入口；命令单独走 TradingCommandProvider，不持有 native handle。
 * 失败语义：权威为空、JSON 结构异常或读取异常均返回空，不伪造 NAV 或订单。
 * 最近修改：2026-12-09 02:01:38 +08:00
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;

/** Stage 5 基金只读 UI 适配器。 */
final class StarsectorFundUiProvider implements FundUiProvider {
  private static final Logger LOG = Logger.getLogger(StarsectorFundUiProvider.class);
  private static final long FAILURE_LOG_INTERVAL_MILLIS = 30_000L;

  private long lastFailureLogMillis;

  @Override
  public Optional<FundUiViewV1> read() {
    try {
      Optional<LiveRuntimeClientV1.FundViewV1> source = SectorBourseModPlugin.fundView(null);
      if (!source.isPresent()) {
        return Optional.empty();
      }
      return Optional.of(map(source.get()));
    } catch (RuntimeException | LinkageError failure) {
      logFailure(failure);
      return Optional.empty();
    }
  }

  private void logFailure(Throwable failure) {
    long now = System.currentTimeMillis();
    if (now - lastFailureLogMillis < FAILURE_LOG_INTERVAL_MILLIS) {
      return;
    }
    lastFailureLogMillis = now;
    LOG.warn("[SXB][FUND][UI] Fund view read failed closed.", failure);
  }

  private static FundUiViewV1 map(LiveRuntimeClientV1.FundViewV1 source) {
    try {
      JSONObject result = new JSONObject(source.viewJson());
      JSONArray definitionsJson = result.getJSONArray("definitions");
      JSONArray ordersJson = result.getJSONArray("orders");
      JSONArray runtimeJson = result.getJSONArray("runtime");
      List<FundDefinitionUiV1> definitions =
          new ArrayList<FundDefinitionUiV1>(definitionsJson.length());
      for (int index = 0; index < definitionsJson.length(); index++) {
        definitions.add(mapDefinition(definitionsJson.getJSONObject(index)));
      }
      List<FundRuntimeUiV1> runtimes = new ArrayList<FundRuntimeUiV1>(runtimeJson.length());
      for (int index = 0; index < runtimeJson.length(); index++) {
        runtimes.add(mapRuntime(runtimeJson.getJSONObject(index)));
      }
      List<FundOrderUiV1> orders = new ArrayList<FundOrderUiV1>(ordersJson.length());
      for (int index = 0; index < ordersJson.length(); index++) {
        orders.add(mapOrder(ordersJson.getJSONObject(index)));
      }
      return new FundUiViewV1(source.observation().sequence(), definitions, runtimes, orders);
    } catch (JSONException | IllegalArgumentException failure) {
      throw new IllegalStateException("fund view JSON is malformed", failure);
    }
  }

  private static FundDefinitionUiV1 mapDefinition(JSONObject value) throws JSONException {
    JSONObject feePolicy = value.getJSONObject("feePolicy");
    JSONObject calendarPolicy = value.getJSONObject("calendarPolicy");
    JSONObject quotaPolicy = value.getJSONObject("quotaPolicy");
    return new FundDefinitionUiV1(
        value.getString("fundId"),
        FundKindUiV1.fromPersisted(value.getString("fundKind")),
        value.getString("displayNameKey"),
        value.getString("baseCurrency"),
        underlyingReference(value.optJSONObject("underlying")),
        feePolicy.getLong("managementFeePpmPerDay"),
        feePolicy.getLong("subscriptionFeePpm"),
        feePolicy.getLong("redemptionFeePpm"),
        quotaPolicy.getLong("dailySubscriptionAmount"),
        quotaPolicy.getLong("dailyRedemptionUnits"),
        calendarPolicy.getLong("windowIntervalTicks"),
        calendarPolicy.getLong("submissionCutoffOffsetTicks"),
        calendarPolicy.getLong("confirmationDelayTicks"),
        calendarPolicy.getLong("settlementDelayTicks"));
  }

  private static FundRuntimeUiV1 mapRuntime(JSONObject value) throws JSONException {
    return new FundRuntimeUiV1(
        value.getString("fundId"),
        FundLifecycleUiV1.fromPersisted(value.optString("status", "")),
        optionalLong(value, "finalNavRaw"),
        optionalLong(value, "terminationStartedTick"),
        optionalLong(value, "terminationCompletedTick"));
  }

  static FundOrderUiV1 mapOrder(JSONObject value) throws JSONException {
    return new FundOrderUiV1(
        value.getString("orderId"),
        value.getString("fundId"),
        FundOrderSideUiV1.fromPersisted(value.optString("side", "")),
        FundOrderStatusUiV1.fromPersisted(value.optString("status", "")),
        value.optLong("submissionSequence", 0L),
        value.optLong("submittedTick", 0L),
        value.optLong("quotaDay", 0L),
        optionalLong(value, "requestedAmount"),
        optionalLong(value, "requestedUnits"),
        optionalLong(value, "acceptedAmount"),
        optionalLong(value, "acceptedUnits"),
        optionalLong(value, "queuedAmount"),
        optionalLong(value, "queuedUnits"),
        optionalLong(value, "confirmedNav"),
        optionalLong(value, "confirmedUnits"),
        optionalLong(value, "subscriptionFee"),
        optionalLong(value, "redemptionFee"),
        optionalLong(value, "queuePosition"),
        optionalLong(value, "settlementTick"),
        optionalLong(value, "settledTick"),
        value.optString("reasonCode", ""));
  }

  private static String underlyingReference(JSONObject value) {
    if (value == null) {
      return "UNAVAILABLE";
    }
    String kind = value.optString("kind", "");
    if ("COMPOSITE_INDEX".equals(kind)) {
      return value.optString("indexId", "UNAVAILABLE");
    }
    if ("MONEY_MARKET".equals(kind)) {
      return value.optString("policyId", "UNAVAILABLE");
    }
    JSONObject composite = value.optJSONObject("compositeIndex");
    if (composite != null) {
      return composite.optString("indexId", "UNAVAILABLE");
    }
    JSONObject moneyMarket = value.optJSONObject("moneyMarket");
    if (moneyMarket != null) {
      return moneyMarket.optString("policyId", "UNAVAILABLE");
    }
    return "UNAVAILABLE";
  }

  private static OptionalLong optionalLong(JSONObject value, String field) {
    if (!value.has(field) || value.isNull(field)) {
      return OptionalLong.empty();
    }
    long parsed = value.optLong(field, Long.MIN_VALUE);
    return parsed == Long.MIN_VALUE ? OptionalLong.empty() : OptionalLong.of(parsed);
  }
}
