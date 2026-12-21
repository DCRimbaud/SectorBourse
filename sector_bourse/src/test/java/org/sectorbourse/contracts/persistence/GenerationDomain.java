// 规范生成域枚举，定义 market/accounts/companies/corporate/history/journal 六个域。
// keySuffix 为持久化键后缀与 manifest 稳定字段；除 history 可选外其余域均为必需。
// key(GenerationId) 生成形如 sector_bourse.gen.<generation>.<suffix> 的唯一物理键。

package org.sectorbourse.contracts.persistence;

/**
 * 规范的生成域及其必需部分规则。
 *
 * <p>域名是持久化的键后缀和稳定的 manifest 字段。只有 history 可以是 可选的；market、accounts、companies、corporate 和 journal
 * 是必需的。
 */
public enum GenerationDomain {
  /** 市场、价格、指数、新闻和采样状态。 */
  MARKET("market", true),

  /** 现金、持仓、订单、预留和账户投影。 */
  ACCOUNTS("accounts", true),

  /** 系统和玩家公司的静态与价格状态。 */
  COMPANIES("companies", true),

  /** 公司行为、托管、披露、审计和锁定期。 */
  CORPORATE("corporate", true),

  /** 可选的图表、成交和账户曲线历史。 */
  HISTORY("history", false),

  /** 存档、迁移、钱包、账本和幂等性证据。 */
  JOURNAL("journal", true);

  /** 规范的小写键后缀。 */
  private final String keySuffix;

  /** 每个 generation manifest 是否必须包含此域。 */
  private final boolean required;

  GenerationDomain(String keySuffix, boolean required) {
    this.keySuffix = keySuffix;
    this.required = required;
  }

  /**
   * 返回规范的小写键后缀。
   *
   * @return 持久化的域后缀
   */
  public String keySuffix() {
    return keySuffix;
  }

  /**
   * 测试此域在每个 generation 中是否为必需。
   *
   * @return 除 history 外的所有域均为 {@code true}
   */
  public boolean isRequired() {
    return required;
  }

  /**
   * 为 generation 域构建唯一的规范物理键。
   *
   * @param generationId generation 标识
   * @return 规范的 generation 域键
   * @throws NullPointerException 如果 {@code generationId} 为 {@code null}
   */
  public String key(GenerationId generationId) {
    if (generationId == null) {
      throw new NullPointerException("generationId");
    }
    return "sector_bourse.gen." + generationId.value() + "." + keySuffix;
  }
}
