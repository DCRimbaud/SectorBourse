/*
 * 职责：按不可变契约对象身份缓存跨日稳定的经济协议 DTO，避免每天重复编码目录与策略。
 * 数据流：调用方提供 CompanyCatalogV1 或 EconomyCompanyProjectionPolicyV1，输出只读 typed DTO；
 *        同一对象命中缓存，任何目录替换或新策略对象都会立即重新编码，不比较猜测性的内容相等。
 * 边界：只缓存项目自己的不可变契约对象；绝不缓存 MarketAPI、Industry、CommodityOnMarketAPI 等
 *       可能在运行期被游戏或 Mod 修改的原始对象，也不缓存任何市场事实、哈希或业务结论。
 * 线程/生命周期：只允许 Campaign 主线程访问，使用 ThreadLocal 隔离跨线程并发；键用 WeakReference
 *                 持有，避免已关闭存档的旧目录被静态缓存强引用而不能回收。
 * 失败语义：编码函数抛出的任何校验或运行时异常直接向上传播，不发布半编码缓存；失败时键保持未命中。
 * 已知风险：返回数组只供当前调用构造请求，任何调用方都不得原地修改其中的 DTO；若未来复用生成层
 *           协议写入，必须保持只读序列化，不能把可变请求状态写回该缓存。
 */
package org.sectorbourse.adapters.starsector.observation;

import java.lang.ref.WeakReference;
import java.util.Objects;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionPolicyV1;
import sxb.protocol.SxbEconomyCompanyProjectionCatalogEntryRequestV1T;
import sxb.protocol.SxbEconomyCompanyProjectionPolicyRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyCatalogEntryRequestV1T;
import sxb.protocol.SxbEconomyObservationAssemblyPolicyRequestV1T;

/** 跨日稳定且按对象身份失效的经济 wire 编码缓存。 */
final class StableEconomyWireCacheV1 {
  private static final ThreadLocal<ScopeV1> CURRENT = ThreadLocal.withInitial(ScopeV1::new);

  private StableEconomyWireCacheV1() {}

  static SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] projectionCatalog(
      CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    ScopeV1 scope = CURRENT.get();
    CompanyCatalogV1 cached = dereference(scope.projectionCatalogKey);
    if (cached != catalog) {
      // 先完成整份编码，再同时替换键和值；异常时旧缓存仍保持完整，不会出现新键配旧数组。
      SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] encoded =
          StarsectorEconomyCompanyProjectionAdapterV1.encodeCatalogDirect(catalog);
      scope.projectionCatalogKey = new WeakReference<CompanyCatalogV1>(catalog);
      scope.projectionCatalogValue = encoded;
      return encoded;
    }
    return scope.projectionCatalogValue;
  }

  static SxbEconomyCompanyProjectionPolicyRequestV1T projectionPolicy(
      EconomyCompanyProjectionPolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    ScopeV1 scope = CURRENT.get();
    EconomyCompanyProjectionPolicyV1 cached = dereference(scope.projectionPolicyKey);
    if (cached != policy) {
      SxbEconomyCompanyProjectionPolicyRequestV1T encoded =
          StarsectorEconomyCompanyProjectionAdapterV1.encodePolicyDirect(policy);
      scope.projectionPolicyKey = new WeakReference<EconomyCompanyProjectionPolicyV1>(policy);
      scope.projectionPolicyValue = encoded;
      return encoded;
    }
    return scope.projectionPolicyValue;
  }

  static SxbEconomyObservationAssemblyCatalogEntryRequestV1T[] observationCatalog(
      CompanyCatalogV1 catalog) {
    Objects.requireNonNull(catalog, "catalog");
    ScopeV1 scope = CURRENT.get();
    CompanyCatalogV1 cached = dereference(scope.observationCatalogKey);
    if (cached != catalog) {
      SxbEconomyObservationAssemblyCatalogEntryRequestV1T[] encoded =
          StarsectorEconomyTypedWireV1.encodeObservationCatalogDirect(catalog);
      scope.observationCatalogKey = new WeakReference<CompanyCatalogV1>(catalog);
      scope.observationCatalogValue = encoded;
      return encoded;
    }
    return scope.observationCatalogValue;
  }

  static SxbEconomyObservationAssemblyPolicyRequestV1T observationPolicy(
      EconomyCompanyProjectionPolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    ScopeV1 scope = CURRENT.get();
    EconomyCompanyProjectionPolicyV1 cached = dereference(scope.observationPolicyKey);
    if (cached != policy) {
      SxbEconomyObservationAssemblyPolicyRequestV1T encoded =
          StarsectorEconomyTypedWireV1.encodeObservationPolicyDirect(policy);
      scope.observationPolicyKey = new WeakReference<EconomyCompanyProjectionPolicyV1>(policy);
      scope.observationPolicyValue = encoded;
      return encoded;
    }
    return scope.observationPolicyValue;
  }

  private static <T> T dereference(WeakReference<T> reference) {
    return reference == null ? null : reference.get();
  }

  private static final class ScopeV1 {
    private WeakReference<CompanyCatalogV1> projectionCatalogKey;
    private SxbEconomyCompanyProjectionCatalogEntryRequestV1T[] projectionCatalogValue;
    private WeakReference<EconomyCompanyProjectionPolicyV1> projectionPolicyKey;
    private SxbEconomyCompanyProjectionPolicyRequestV1T projectionPolicyValue;
    private WeakReference<CompanyCatalogV1> observationCatalogKey;
    private SxbEconomyObservationAssemblyCatalogEntryRequestV1T[] observationCatalogValue;
    private WeakReference<EconomyCompanyProjectionPolicyV1> observationPolicyKey;
    private SxbEconomyObservationAssemblyPolicyRequestV1T observationPolicyValue;
  }
}
