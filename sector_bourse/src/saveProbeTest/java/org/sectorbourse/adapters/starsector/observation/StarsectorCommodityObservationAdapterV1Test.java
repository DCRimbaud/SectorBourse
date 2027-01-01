/*
 * 测试职责：保护轻量日开商品采集仍携带分类与公司资格所需的合法性事实。
 * 边界：只使用接口代理，不读取游戏对象、正式存档或原生运行时；跨市场统计的省略行为单独断言。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class StarsectorCommodityObservationAdapterV1Test {
  @Test
  void lightweightCaptureKeepsLegalSupplyWithoutReadingCrossMarketMetrics() {
    AtomicBoolean crossMarketRead = new AtomicBoolean(false);
    CommodityOnMarketAPI commodity =
        proxy(
            CommodityOnMarketAPI.class,
            (instance, method, arguments) -> {
              switch (method.getName()) {
                case "getId":
                  return "ore";
                case "getCommodity":
                  return null;
                case "isIllegal":
                  return Boolean.FALSE;
                case "isSupplyLegal":
                  return Boolean.TRUE;
                case "isDemandLegal":
                  return Boolean.TRUE;
                case "getAvailable":
                  return Integer.valueOf(12);
                case "getMaxSupply":
                  return Integer.valueOf(20);
                case "getExportIncome":
                  return Integer.valueOf(5);
                case "getCommodityMarketData":
                  crossMarketRead.set(true);
                  return null;
                default:
                  return defaultValue(instance, method, arguments);
              }
            });
    MarketAPI market =
        proxy(
            MarketAPI.class,
            (instance, method, arguments) -> defaultValue(instance, method, arguments));

    GameCommodityObservation observation =
        new StarsectorCommodityObservationAdapterV1().capture(market, commodity, false);

    assertFalse(observation.illegal(), "违禁状态不能因轻量采集被重置为 false");
    assertTrue(observation.supplyLegal(), "合法供给市场必须保留给 Rust 分类器");
    assertTrue(observation.demandLegal(), "合法需求状态必须保留给 Rust 分类器");
    assertFalse(crossMarketRead.get(), "轻量日开路径不应读取昂贵的跨市场统计");
  }

  private static Object defaultValue(Object instance, Method method, Object[] arguments) {
    if (instance != null && method.getName().equals("equals") && arguments != null) {
      return Boolean.valueOf(instance == arguments[0]);
    }
    Class<?> type = method.getReturnType();
    if (!type.isPrimitive()) {
      return null;
    }
    if (type == boolean.class) {
      return Boolean.FALSE;
    }
    if (type == char.class) {
      return Character.valueOf('\0');
    }
    if (type == byte.class) {
      return Byte.valueOf((byte) 0);
    }
    if (type == short.class) {
      return Short.valueOf((short) 0);
    }
    if (type == int.class) {
      return Integer.valueOf(0);
    }
    if (type == long.class) {
      return Long.valueOf(0L);
    }
    if (type == float.class) {
      return Float.valueOf(0F);
    }
    if (type == double.class) {
      return Double.valueOf(0D);
    }
    return null;
  }

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
  }
}
