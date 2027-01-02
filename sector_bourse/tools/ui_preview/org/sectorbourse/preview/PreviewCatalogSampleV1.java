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

  static final String CANDIDATE_COMPANY = "慈爱生物医药";
  static final String CANDIDATE_FACTION = "霸主";
  static final String CANDIDATE_CATEGORY = "医药生科";
  static final String CANDIDATE_SHORT_STATUS = "候选";
  static final String CANDIDATE_CATALOG_STATUS = "候选 / 产业未覆盖";

  static final String[] PUBLIC_NAMES = {
    "参议材料工业",
    "堡居国际",
    "炉心能源",
    "军团星际航务",
    "丰廷食品集团",
    "军械重工集团",
    "凯旋生物医药",
    "铁律资源",
    "铜冠材料工业",
    "星网材料科技",
    "乡集集团",
    "明火能源系统",
    "路航船员服务",
    "自由圃农产集团",
    "轨道重工集团",
    "巡诊生物医药",
    "边矿资源",
    "炉栈材料工业",
    "静修精密工业",
    "济民控股",
    "烛火能源",
    "朝圣星际航务",
    "天佑农产集团",
    "圣工机械集团"
  };

  static final String[] PUBLIC_TICKERS = {
    "SEM", "CIT", "HEE", "LIM", "HGR",
    "ARM", "TRB", "IRR", "OPP", "STT",
    "OWN", "OES", "RCS", "EEP", "AIL",
    "CIR", "BRE", "ORG", "CPI", "MEH",
    "CAN", "PIM", "PAG", "CTW"
  };

  static final String[] PUBLIC_FACTIONS = {
    "霸主", "霸主", "霸主", "霸主", "霸主",
    "霸主", "霸主", "霸主", "霸主", "独立",
    "独立", "独立", "独立", "独立", "独立",
    "独立", "独立", "独立", "卢德教会", "卢德教会",
    "卢德教会", "卢德教会", "卢德教会", "卢德教会"
  };

  static final String[] PUBLIC_SECTORS = {
    "先进材料", "消费品", "能源加工", "舰队勤务", "食品生产",
    "重工业", "医药生科", "采矿", "精炼", "先进材料",
    "消费品", "能源加工", "舰队勤务", "食品生产", "重工业",
    "医药生科", "采矿", "精炼", "先进材料", "消费品",
    "能源加工", "舰队勤务", "食品生产", "重工业"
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
    "慈爱生物医药",
    "尘誓资源",
    "戒律材料工业",
    "议盟材料科技",
    "港盟实业",
    "日衡能源",
    "群港船员服务",
    "德墨农产集团",
    "盟舰工业系统",
    "盟医生物医药",
    "经纬资源",
    "星衡材料工业"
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
