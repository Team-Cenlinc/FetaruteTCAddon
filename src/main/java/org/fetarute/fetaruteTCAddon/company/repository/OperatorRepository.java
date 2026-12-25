package org.fetarute.fetaruteTCAddon.company.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.fetarute.fetaruteTCAddon.company.model.Operator;
import org.fetarute.fetaruteTCAddon.storage.api.StorageException;

/** 运营商仓库接口。 */
public interface OperatorRepository {

  Optional<Operator> findById(UUID id);

  Optional<Operator> findByCompanyAndCode(UUID companyId, String code);

  List<Operator> listByCompany(UUID companyId);

  /**
   * 按 UUID 保存运营商，代码去掉首尾空格后在所有公司间不分大小写唯一。
   *
   * @throws DuplicateCodeException 其他运营商已经占用这个代码
   */
  Operator save(Operator operator);

  /** 注册冲突不包含对方公司信息，命令可直接向玩家提示更换代码。 */
  final class DuplicateCodeException extends StorageException {
    public DuplicateCodeException(String code) {
      super("运营商代码已占用: " + code);
    }
  }

  void delete(UUID id);
}
