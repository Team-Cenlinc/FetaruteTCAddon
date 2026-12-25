package org.fetarute.fetaruteTCAddon.passport;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.fetarute.fetaruteTCAddon.company.api.PlayerIdentityService;
import org.fetarute.fetaruteTCAddon.company.model.IdentityAuthType;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/** 只在护照的单线程写队列内使用。短暂故障立即重试一次，仍失败的乘车区间按玩家保序， 在下次结算、查询或关闭旧连接池前重放。每个区间带原旅程 ID 与下标，提交后断线也能安全重试。 */
final class PassportWrites {
  private static final int MAX_PENDING = 4096;
  private final Map<UUID, ArrayDeque<Write>> pending = new HashMap<>();
  private final AtomicInteger queued = new AtomicInteger();

  /** 尚有失败后待补记的区间，不能在它们仍引用旧码时提交改码。 */
  boolean hasPending() {
    return queued.get() > 0;
  }

  private record Write(
      StorageProvider provider,
      AchievementBook book,
      UUID player,
      String name,
      Optional<Passport.Leg> leg) {
    PassportRepository.Result commit() {
      var identity =
          new PlayerIdentityService(provider.playerIdentities())
              .ensureIdentity(player, Optional.of(name), IdentityAuthType.ONLINE);
      return provider.passports().settle(identity.id(), leg, book);
    }
  }

  /** 每次提交后即将解锁项交给本轮通知列表。即使后续区间仍写入失败，也不会丢弃已经补记成功的提示。 岗位记录本身可追溯，查询也可重发。只缓存无法从其他表重建的乘车区间。 */
  Passport settle(
      StorageProvider provider,
      AchievementBook book,
      UUID player,
      String name,
      Optional<Passport.Leg> leg,
      Consumer<List<AchievementBook.Rule>> earned) {
    var current = new Write(provider, book, player, name, leg);
    try {
      replay(player, result -> earned.accept(result.earned()));
      PassportRepository.Result result;
      try {
        result = current.commit();
      } catch (StorageException ex) {
        if (leg.isEmpty()) {
          throw ex;
        }
        result = current.commit();
      }
      earned.accept(result.earned());
      return result.passport();
    } catch (StorageException ex) {
      if (leg.isPresent()) {
        if (queued.get() >= MAX_PENDING) {
          throw new StorageException("待补记区间已满，本段未保存", ex);
        }
        pending.computeIfAbsent(player, ignored -> new ArrayDeque<>()).addLast(current);
        queued.incrementAndGet();
      }
      throw ex;
    }
  }

  private void replay(UUID player, Consumer<PassportRepository.Result> committed) {
    var queue = pending.get(player);
    if (queue == null) {
      return;
    }
    while (!queue.isEmpty()) {
      var result = queue.getFirst().commit();
      queue.removeFirst();
      queued.decrementAndGet();
      committed.accept(result);
    }
    pending.remove(player);
  }

  /** 旧队列退出前最后尝试一次，绝不将旧数据库的区间写进重载后的新数据库。 */
  void flush(Consumer<String> warn) {
    for (var player : java.util.List.copyOf(pending.keySet())) {
      try {
        replay(player, ignored -> {});
      } catch (RuntimeException ex) {
        warn.accept("未能补记旅行护照：" + player + " 剩余区间 " + pending.get(player).size() + " " + ex);
      }
    }
  }
}
