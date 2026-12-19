/*
 * 职责：集中提供与正式公司目录、运行时口径一致的离线预览样本。
 * 输入/输出：固定字符串与数值；不读取游戏、存档或运行时。
 * 不变量：公司名、Ticker、势力、规范行业与状态词均来自当前目录/运行时词表，不生成伪代码。
 * 边界：只供 Java2D 示意渲染；真实 Campaign 数据与字体/DPI 仍由实机验证。
 */
package org.sectorbourse.preview;

/** Java2D 预览共用的目录样本；数值保持跨页面一致，不作为业务真值。 */
final class PreviewCatalogSampleV1 {
  static final String DEFAULT_COMPANY = "科尔文材料集团";
  static final String DEFAULT_TICKER = "CMG";
  static final String DEFAULT_FACTION = "霸主";
  static final String DEFAULT_SECTOR = "采矿";
  static final String DEFAULT_PRICE = "1367.70";
  static final long DEFAULT_PRICE_RAW = 13_677_000L;
  static final long DEFAULT_PREVIOUS_PRICE_RAW = 13_665_000L;
  static final String DEFAULT_DAY_CHANGE = "+0.09%";
  static final String DEFAULT_DAY_DELTA = "+1.20";
  static final String DEFAULT_WEEK_CHANGE = "+1.20%";
  static final String DEFAULT_ASSET_SIZE = "13.68B cr";
  static final String DEFAULT_BUSINESS_TITLE = "科尔文材料集团 - 采矿 - 有机物、矿石";

  static final String CANDIDATE_COMPANY = "霸主前沿产业集团";
  static final String CANDIDATE_FACTION = "霸主";
  static final String CANDIDATE_CATEGORY = "边疆";
  static final String CANDIDATE_SHORT_STATUS = "候选";
  static final String CANDIDATE_CATALOG_STATUS = "候选 / 产业未覆盖";

  static final String[] PUBLIC_NAMES = {
    "晶格材料集团",
    "圣化金属合作社",
    "德拉孔舰队系统",
    "科尔文材料集团",
    "奥雷利安工业集团",
    "哈尔登民生集团",
    "三相基因集团",
    "速子矢量集团",
    "远洋系统集团",
    "德墨忒尔农业集团",
    "子午线金属集团",
    "萨耳珀东工业集团",
    "辛达安达拉达动力",
    "普拉克斯民生供应集团",
    "天佑丰收信托",
    "自由农户合作社",
    "边疆材料集团",
    "轨道工厂制造公司",
    "深锚资源系统",
    "天工集团",
    "流光工坊集团",
    "诺维斯民生集团",
    "钯金材料集团",
    "维拉工业集团"
  };

  static final String[] PUBLIC_TICKERS = {
    "LMG", "SMT", "DFS", "CMG", "AIG",
    "HPG", "TRI", "TVS", "PDY", "DMT",
    "MMD", "SAR", "AFP", "PCS", "PRV",
    "FAC", "FMT", "OFM", "NAI", "CFG",
    "LAG", "NPG", "PMG", "VEI"
  };

  static final String[] PUBLIC_FACTIONS = {
    "天工联合", "卢德教会", "辛达强权", "霸主", "霸主",
    "霸主", "速子科技", "速子科技", "速子科技", "英仙座联盟",
    "英仙座联盟", "英仙座联盟", "辛达强权", "辛达强权", "卢德教会",
    "独立", "独立", "独立", "第九战斗群", "天工联合",
    "天工联合", "人类帝国", "人类帝国", "人类帝国"
  };

  static final String[] PUBLIC_SECTORS = {
    "采矿", "采矿", "防务", "采矿", "重工业",
    "农业", "生命科学", "科研服务", "物流", "农业",
    "精炼", "重工业", "能源加工", "商业服务", "农业",
    "农业", "精炼", "重工业", "采矿", "消费品",
    "消费品", "农业", "采矿", "重工业"
  };

  static final String[] PUBLIC_PRICES = {
    "1692.00", "1143.00", "1411.50", "1367.70", "1596.00",
    "1122.00", "1329.00", "1236.00", "880.50", "948.00",
    "1186.50", "1537.50", "1264.50", "834.00", "1041.00",
    "717.00", "1068.00", "1479.00", "1026.00", "1444.50",
    "879.00", "936.00", "1113.00", "1255.50"
  };

  static final String[] PUBLIC_WEEK_CHANGES = {
    "+4.80%", "+3.60%", "+2.90%", "+1.20%", "+0.50%",
    "+0.30%", "+0.20%", "+0.10%", "-0.10%", "-0.20%",
    "-0.30%", "-0.40%", "-0.60%", "-0.70%", "-0.80%",
    "-0.90%", "-1.10%", "-1.30%", "-1.60%", "-2.10%",
    "-2.20%", "-2.30%", "-2.40%", "-2.50%"
  };

  static final String[] PUBLIC_ASSET_SIZES = {
    "16.92B cr", "11.43B cr", "14.12B cr", "13.68B cr", "15.96B cr",
    "11.22B cr", "13.29B cr", "12.36B cr", "8.81B cr", "9.48B cr",
    "11.87B cr", "15.38B cr", "12.65B cr", "8.34B cr", "10.41B cr",
    "7.17B cr", "10.68B cr", "14.79B cr", "10.26B cr", "14.45B cr",
    "8.79B cr", "9.36B cr", "11.13B cr", "12.56B cr"
  };

  static final String[] PUBLIC_STATUSES = {
    "可交易", "可交易", "可交易", "可交易 · 持仓", "可交易",
    "可交易", "可交易", "可交易", "可交易", "可交易",
    "可交易", "可交易", "可交易", "可交易 · 委托", "可交易",
    "可交易", "可交易", "可交易", "已暂停", "可交易",
    "可交易", "可交易", "可交易", "可交易"
  };

  static final String[] PUBLIC_LIFECYCLES = {
    "上市", "上市", "上市", "上市", "上市",
    "上市", "上市", "上市", "上市", "上市",
    "上市", "上市", "上市", "上市", "上市",
    "上市", "上市", "上市", "停牌", "上市",
    "上市", "上市", "上市", "上市"
  };

  static final String[] CANDIDATE_NAMES = {
    "霸主前沿产业集团",
    "霸主卡西安军医",
    "蓝流渔业合作社",
    "真知消费集团",
    "速子科技前沿产业集团",
    "速子三相生医",
    "英仙萨耳珀东生医",
    "英仙子午线新业",
    "辛达普拉克斯新业",
    "卢德慈誓医疗",
    "自由医师合作社",
    "天工螺旋生医"
  };

  static final String[] CANDIDATE_SHORT_STATUSES = {
    "候选", "候选", "待上市", "待上市", "候选", "候选",
    "候选", "候选", "候选", "候选", "候选", "候选"
  };

  static final String[] CANDIDATE_CATALOG_STATUSES = {
    "候选 / 产业未覆盖", "候选 / 产业未覆盖", "符合条件 / 未上市", "符合条件 / 未上市",
    "候选 / 产业未覆盖", "候选 / 产业未覆盖", "候选 / 产业未覆盖", "候选 / 产业未覆盖",
    "候选 / 产业未覆盖", "候选 / 产业未覆盖", "候选 / 产业未覆盖", "候选 / 产业未覆盖"
  };

  private PreviewCatalogSampleV1() {}

  static int publicIndex(String name) {
    for (int index = 0; index < PUBLIC_NAMES.length; index++) {
      if (PUBLIC_NAMES[index].equals(name)) {
        return index;
      }
    }
    return -1;
  }

  static String publicSector(String name) {
    int index = publicIndex(name);
    return index < 0 ? "" : PUBLIC_SECTORS[index];
  }
}
