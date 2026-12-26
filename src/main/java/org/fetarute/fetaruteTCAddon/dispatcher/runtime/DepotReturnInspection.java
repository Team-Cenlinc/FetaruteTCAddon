package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

import java.util.function.BooleanSupplier;

/** 回库列检只在车头沿轨对准终点销毁牌时接车。信号轮询只可续办同一实体，不能新建工单。 */
@FunctionalInterface
public interface DepotReturnInspection {
  /**
   * @param identity 底层车组引用，用于防止同名新车继承工单
   * @param mayStart 仅在有人能接车时才核验交路、司机与乘客，信号轮询和重复触发恒为否
   * @return 仅当本车正待检或检查中才暂缓本次 DSTY
   */
  boolean hold(String name, String track, Object identity, BooleanSupplier mayStart);
}
