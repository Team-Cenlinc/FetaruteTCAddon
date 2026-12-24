package org.fetarute.fetaruteTCAddon.dispatcher.runtime;

/** STOP 信号落地到 TrainCarts 时的控车模式。 */
public enum StopControlMode {
  /** 闭塞、授权失败、硬 blocker 等安全边界：立即撤销运动意图并硬停。 */
  HARD_STOP,

  /**
   * 有停车点的制动曲线，例如 STOP waypoint approach。
   *
   * <p>曲线限速不高于当前车速：离停车点还远时只保持车速，不借 STOP 加速。
   */
  BRAKING_TO_PLANNED_STOP,

  /** 延伸授权被拒，按本拍已核验的车头到停车边界的距离制动；不允许补牵引或试验写入。 */
  BRAKING_WITHIN_AUTHORITY,

  /** 已停稳后的保持状态，不允许发车。 */
  DWELL_HOLD
}
