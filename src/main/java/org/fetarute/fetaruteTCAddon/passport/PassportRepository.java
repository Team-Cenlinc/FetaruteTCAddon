package org.fetarute.fetaruteTCAddon.passport;

import java.util.Optional;
import java.util.UUID;

/** 按内部玩家身份原子结算护照；空区间补算历史岗位记录并核对新增成就。 */
public interface PassportRepository {
  Result settle(UUID identity, Optional<Passport.Leg> leg, AchievementBook book);

  /** 事务提交后才能向玩家展示新增的解锁项。 */
  record Result(Passport passport, java.util.List<AchievementBook.Rule> earned) {
    public Result {
      earned = java.util.List.copyOf(earned);
    }
  }
}
