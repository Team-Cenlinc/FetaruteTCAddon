package org.fetarute.fetaruteTCAddon.dispatcher.runtime.control;

import java.util.Optional;

/**
 * 已提交的共享车序与跟驰约束。只收紧原行车许可，不能用于发车或替代进路锁闭。
 *
 * @param position 按前车到后车从 1 编号，正式交接后才重排
 * @param count 仍在保护中的列车数
 * @param locked 未获连续监督，禁止使用上帧的距离和速度
 * @param limit 前车施加的附加约束。首车刚交接的一帧可能仍受原前车限制
 */
public record SectionIndication(int position, int count, boolean locked, Optional<Limit> limit) {
  public SectionIndication {
    if (position < 1
        || position > count
        || (locked && limit.isPresent())
        || (!locked && position > 1 && limit.isEmpty())) {
      throw new IllegalArgumentException("共享区车序或约束无效");
    }
  }

  /** 监督失效或已无可用空间。只在附加限制内判断，返回否仍须检查固定许可。 */
  public boolean prohibitsMovement() {
    return locked || limit.filter(value -> value.capBps() <= 0 || value.blocks() <= 0).isPresent();
  }

  /** 观测失效时只保留身份，禁止把上一帧变成继续运行的依据。 */
  public SectionIndication freeze() {
    return locked ? this : new SectionIndication(position, count, true, Optional.empty());
  }

  /**
   * 从本帧车头量到跟驰界限，已扣除定位延迟和线路停车余量。固定侧约束仍须单独核验。
   *
   * @param blocks 可用距离（格）
   * @param capBps 当前附加限速（格/秒），零表示禁止移动
   */
  public record Limit(double blocks, double capBps) {
    public Limit {
      if (!Double.isFinite(blocks) || blocks < 0 || !Double.isFinite(capBps) || capBps < 0) {
        throw new IllegalArgumentException("跟驰约束无效");
      }
    }
  }
}
