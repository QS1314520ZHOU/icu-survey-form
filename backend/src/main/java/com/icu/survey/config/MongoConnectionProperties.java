package com.icu.survey.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * application.yml 中的 mongo.* 连接配置。
 * 主库 SmartCare：汇总表 / 填报表；center.database 为 DataCenter 第二库。
 */
@Configuration
@ConfigurationProperties(prefix = "mongo")
public class MongoConnectionProperties {

    private String host = "127.0.0.1";
    private int port = 27017;
    private String database = "SmartCare";
    private String username = "";
    private String password = "";
    private String authSource = "admin";
    private Center center = new Center();

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getDatabase() {
        return database;
    }

    public void setDatabase(String database) {
        this.database = database;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getAuthSource() {
        return authSource;
    }

    public void setAuthSource(String authSource) {
        this.authSource = authSource;
    }

    public Center getCenter() {
        return center;
    }

    public void setCenter(Center center) {
        this.center = center;
    }

    /** 构建 Spring/Mongo 可用 URI（无凭据时不含 userinfo） */
    public String buildUri() {
        StringBuilder sb = new StringBuilder();
        sb.append("mongodb://");
        String user = username == null ? "" : username.trim();
        String pass = password == null ? "" : password;
        if (!user.isEmpty()) {
            sb.append(user);
            if (!pass.isEmpty()) {
                sb.append(':').append(pass);
            }
            sb.append('@');
        }
        sb.append(host == null || host.isEmpty() ? "127.0.0.1" : host);
        sb.append(':').append(port <= 0 ? 27017 : port);
        sb.append('/');
        sb.append(database == null || database.isEmpty() ? "SmartCare" : database);
        boolean hasAuth = !user.isEmpty();
        String auth = authSource == null ? "" : authSource.trim();
        if (hasAuth && !auth.isEmpty()) {
            sb.append("?authSource=").append(auth);
        }
        return sb.toString();
    }

    public static class Center {
        private String database = "DataCenter";

        public String getDatabase() {
            return database;
        }

        public void setDatabase(String database) {
            this.database = database;
        }
    }
}
