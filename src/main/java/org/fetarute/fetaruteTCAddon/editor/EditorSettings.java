package org.fetarute.fetaruteTCAddon.editor;

import java.net.URI;
import java.util.Optional;
import org.bukkit.configuration.ConfigurationSection;

/** 编辑器只接收服主指定的站点根地址。显式开启本机测试时才允许回环明文传输，业务仍强制加密。 */
public record EditorSettings(URI site, URI relay, boolean trustedLogin) {
  public static Optional<EditorSettings> read(ConfigurationSection config) {
    if (!config.getBoolean("editor.enabled", false)) {
      return Optional.empty();
    }
    boolean local = config.getBoolean("editor.local-test", false);
    return Optional.of(
        new EditorSettings(
            origin(config.getString("editor.site", ""), local),
            origin(config.getString("editor.relay", ""), local),
            config.getBoolean("editor.trusted-login", false)));
  }

  private static URI origin(String address, boolean local) {
    URI uri = URI.create(address);
    boolean https = "https".equals(uri.getScheme());
    boolean loopback = local && "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
    if ((!https && !loopback)
        || uri.getHost() == null
        || uri.getRawUserInfo() != null
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null
        || (!uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath()))
        || uri.getPort() > 65535
        || uri.getPort() == 0) {
      throw new IllegalArgumentException("无效的编辑器地址");
    }
    return uri.resolve("/");
  }

  URI socket() {
    String scheme = "https".equals(relay.getScheme()) ? "wss" : "ws";
    return URI.create(scheme + "://" + relay.getRawAuthority() + "/v2/ws");
  }
}
