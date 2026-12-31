package org.fetarute.fetaruteTCAddon.dispatcher.schedule.occupancy;

/** 分段试验在正式账本内的附加门控。只负责否决或证明一对车可以共享一个内部资源。 合法请求仍须逐项通过原有方向锁、队列和其余实占判断。所有查询均只读，禁止回调世界或访问存储。 */
public interface SectionFence {
  /** 即使原 claim 因卸载或清理消失，也要保留区内保护。 */
  boolean permits(OccupancyRequest request);

  /** 只在换入名单时检查。不同会话不能共用保护范围、逻辑列车或车厢。 */
  boolean conflictsWith(SectionFence other);

  boolean protects(OccupancyResource resource);

  /** 本车实测车体（含两次观测出清前的车尾）是否仍压着内部边。只能阻止释放，不能申请新资源。 */
  boolean coversBody(String train, OccupancyResource resource);

  /** 仅原名可以参与共享。 */
  boolean member(String train);

  /** 撤权和清理要覆盖账本视为同一列车的所有拆编别名。 */
  boolean coversTrain(String train);

  /** 在账本锁内提交交接前再次校验，不凭旧的预览结果释放。 */
  boolean fresh();

  /** 账本整车释放或重建时立即丢弃许可。此回调在锁内只置失效标记。 */
  void revoke();

  boolean shares(OccupancyRequest request, OccupancyResource resource, OccupancyClaim other);
}
