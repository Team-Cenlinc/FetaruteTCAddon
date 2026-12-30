package org.fetarute.fetaruteTCAddon.dispatcher.node;

/** 描述节点的功能类型，调度逻辑会根据类型加载不同的行为。 */
public enum NodeType {
  DEPOT,
  STATION,
  WAYPOINT,
  DESTINATION,
  SWITCHER,
  /** TrainCarts 的 {@code [portal]} 牌子（MyWorlds 传送门）所在的轨道：图在这里断开，经传送门连接接到另一个世界。 */
  PORTAL,
  /**
   * 自动闭塞点：建图时在普通轨与 TCC 长区间里按间隔自动生成的匿名中间节点，没有牌子。
   *
   * <p>只用来细分闭塞与记录进度：在图逻辑里按"不带元数据的普通区间点"处理，不进牌子注册表、运行图与对外 API，也不会被写成 TrainCarts destination。
   */
  AUTO_BLOCK
}
