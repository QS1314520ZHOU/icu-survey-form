package com.icu.survey.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * application.yml 中的 mongo.* 连接配置。
 * 主库 SmartCare：汇总表 / 填报表。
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

}
