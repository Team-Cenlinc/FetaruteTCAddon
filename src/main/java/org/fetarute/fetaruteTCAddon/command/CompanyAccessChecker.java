package org.fetarute.fetaruteTCAddon.command;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.fetarute.fetaruteTCAddon.company.api.PlayerIdentityService;
import org.fetarute.fetaruteTCAddon.company.model.CompanyMember;
import org.fetarute.fetaruteTCAddon.company.model.MemberRole;
import org.fetarute.fetaruteTCAddon.company.model.PlayerIdentity;
import org.fetarute.fetaruteTCAddon.storage.api.StorageProvider;

/**
 * 命令层“公司权限”判定工具：统一成员可见性与管理权限规则。
 *
 * <p>约定：
 *
 * <ul>
 *   <li>管理员（{@code fetarute.admin}）可见/可管所有公司。
 *   <li>普通玩家必须是公司成员才可读取；具备 {@code OWNER/MANAGER} 才可管理。
 *   <li>Tab 补全阶段禁止“创建身份”（避免补全触发写操作）。
 * </ul>
 */
public final class CompanyAccessChecker {

  private CompanyAccessChecker() {}

  /** 已核验游戏身份的公司权限快照。目录读取和路网导出、修改分别使用两种范围。 */
  public record Scope(Set<UUID> readable, Set<UUID> managed) {
    public Scope {
      readable = Set.copyOf(readable);
      managed = Set.copyOf(managed);
    }

    /** 新授予的权限需重新邀请，已撤销的权限立即从可用范围扣除。 */
    public Scope intersect(Scope current) {
      return new Scope(intersect(readable, current.readable), intersect(managed, current.managed));
    }

    private static Set<UUID> intersect(Set<UUID> a, Set<UUID> b) {
      var result = new java.util.HashSet<>(a);
      result.retainAll(b);
      return result;
    }
  }

  /** 按主线程采集的管理员权限查库，后台调用无需访问 Bukkit 玩家。 */
  public static Scope companyScope(boolean admin, StorageProvider provider, UUID identityId) {
    Set<UUID> readable = new java.util.HashSet<>();
    Set<UUID> managed = new java.util.HashSet<>();
    if (admin) {
      provider.companies().listAll().forEach(company -> readable.add(company.id()));
      return new Scope(readable, readable);
    }
    for (CompanyMember membership : provider.companyMembers().listMemberships(identityId)) {
      readable.add(membership.companyId());
      if (manages(membership.roles())) {
        managed.add(membership.companyId());
      }
    }
    return new Scope(readable, managed);
  }

  private static boolean manages(Set<MemberRole> roles) {
    return roles.contains(MemberRole.OWNER) || roles.contains(MemberRole.MANAGER);
  }

  /** 改码改变全服寻路标识，仅允许公司所有者或全服管理员发起。预览不创建身份。 */
  public static boolean canRenameOperator(Player player, StorageProvider provider, UUID companyId) {
    return player.hasPermission("fetarute.admin")
        || provider
            .playerIdentities()
            .findByPlayerUuid(player.getUniqueId())
            .flatMap(id -> provider.companyMembers().findMembership(companyId, id.id()))
            .map(member -> member.roles().contains(MemberRole.OWNER))
            .orElse(false);
  }

  /** 判断 sender 是否具备读取指定公司的权限（公司成员或管理员）。 */
  public static boolean canReadCompany(
      CommandSender sender, StorageProvider provider, UUID companyId) {
    if (sender == null || provider == null || companyId == null) {
      return false;
    }
    if (sender.hasPermission("fetarute.admin")) {
      return true;
    }
    if (!(sender instanceof Player player)) {
      return false;
    }
    PlayerIdentity identity =
        new PlayerIdentityService(provider.playerIdentities()).requireIdentity(player);
    return provider.companyMembers().findMembership(companyId, identity.id()).isPresent();
  }

  /** 判断 sender 是否具备管理指定公司的权限（Owner/Manager 或管理员）。 */
  public static boolean canManageCompany(
      CommandSender sender, StorageProvider provider, UUID companyId) {
    if (sender == null || provider == null || companyId == null) {
      return false;
    }
    if (sender.hasPermission("fetarute.admin")) {
      return true;
    }
    if (!(sender instanceof Player player)) {
      return false;
    }
    PlayerIdentity identity =
        new PlayerIdentityService(provider.playerIdentities()).requireIdentity(player);
    Optional<CompanyMember> membershipOpt =
        provider.companyMembers().findMembership(companyId, identity.id());
    if (membershipOpt.isEmpty()) {
      return false;
    }
    return manages(membershipOpt.get().roles());
  }

  /**
   * 判断 sender 是否可读取公司，但不创建身份。
   *
   * <p>用于 Tab 补全阶段：若身份尚未建立则返回 false，避免补全触发写操作。
   */
  public static boolean canReadCompanyNoCreateIdentity(
      CommandSender sender, StorageProvider provider, UUID companyId) {
    if (sender == null || provider == null || companyId == null) {
      return false;
    }
    if (sender.hasPermission("fetarute.admin")) {
      return true;
    }
    if (!(sender instanceof Player player)) {
      return false;
    }
    Optional<PlayerIdentity> identityOpt =
        provider.playerIdentities().findByPlayerUuid(player.getUniqueId());
    if (identityOpt.isEmpty()) {
      return false;
    }
    return provider.companyMembers().findMembership(companyId, identityOpt.get().id()).isPresent();
  }

  /**
   * 判断 sender 是否可管理公司，但不创建身份。
   *
   * <p>用于 Tab 补全或“只读查询”阶段：若身份尚未建立则返回 false，避免命令触发写操作。
   */
  public static boolean canManageCompanyNoCreateIdentity(
      CommandSender sender, StorageProvider provider, UUID companyId) {
    if (sender == null || provider == null || companyId == null) {
      return false;
    }
    if (sender.hasPermission("fetarute.admin")) {
      return true;
    }
    if (!(sender instanceof Player player)) {
      return false;
    }
    Optional<PlayerIdentity> identityOpt =
        provider.playerIdentities().findByPlayerUuid(player.getUniqueId());
    if (identityOpt.isEmpty()) {
      return false;
    }
    Optional<CompanyMember> membershipOpt =
        provider.companyMembers().findMembership(companyId, identityOpt.get().id());
    if (membershipOpt.isEmpty()) {
      return false;
    }
    return manages(membershipOpt.get().roles());
  }
}
