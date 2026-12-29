package com.icu.survey.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 将 application.yml 的 mongo.* 拼成 spring.data.mongodb.uri。
 * 空 username/password 不交给 Spring MongoProperties（避免 char[] 绑定失败）。
 * 使用 environment.getProperty 做宽松绑定，兼容 authSource 等驼峰写法。
 */
public class MongoUriEnvironmentPostProcessor implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String host = firstNonEmpty(
                environment.getProperty("mongo.host"),
                "127.0.0.1");
        String portStr = firstNonEmpty(
                environment.getProperty("mongo.port"),
                "27017");
        String database = firstNonEmpty(
                environment.getProperty("mongo.database"),
                "SmartCare");
        String username = environment.getProperty("mongo.username", "");
        String password = environment.getProperty("mongo.password", "");
        String authSource = firstNonEmpty(
                environment.getProperty("mongo.authSource"),
                environment.getProperty("mongo.auth-source"),
                "admin");

        int port = 27017;
        try {
            port = Integer.parseInt(portStr.trim());
        } catch (NumberFormatException ignored) {
            // keep default
        }

        StringBuilder sb = new StringBuilder("mongodb://");
        String user = username == null ? "" : username.trim();
        String pass = password == null ? "" : password;
        if (!user.isEmpty()) {
            sb.append(encode(user));
            if (!pass.isEmpty()) {
                sb.append(':').append(encode(pass));
            }
            sb.append('@');
        }
        sb.append(host.isEmpty() ? "127.0.0.1" : host);
        sb.append(':').append(port <= 0 ? 27017 : port);
        sb.append('/');
        sb.append(database.isEmpty() ? "SmartCare" : database);
        List<String> options = new ArrayList<>();
        if (!user.isEmpty() && !authSource.isEmpty()) {
            options.add("authSource=" + encode(authSource));
        }
        // 数据库不可达时快速失败，避免接口长时间挂起（默认 serverSelection 30s）
        options.add("serverSelectionTimeoutMS=5000");
        options.add("connectTimeoutMS=5000");
        sb.append('?').append(String.join("&", options));

        Map<String, Object> props = new HashMap<>();
        props.put("spring.data.mongodb.uri", sb.toString());
        if (user.isEmpty()) {
            // 不往 MongoProperties 塞空密码
            props.put("spring.data.mongodb.username", "");
            props.put("spring.data.mongodb.password", "");
        }
        environment.getPropertySources().addFirst(new MapPropertySource("mongoFromYaml", props));
    }

    /** URI userinfo/参数百分号编码，密码含 @ : / # 等字符时不破坏连接串 */
    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name())
                    .replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return value;
        }
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }
}
