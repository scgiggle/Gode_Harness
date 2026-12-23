package com.gode;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 桌面后端统一入口，由 desktop 配置显式装配 Harness 组件。 */
@SpringBootApplication(scanBasePackages = "com.gode.desktop")
public class Application {
    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(Application.class);
        // HTTP 接口由已有的本机聊天和题库服务提供，Spring 负责装配及关闭资源。
        application.setWebApplicationType(WebApplicationType.NONE);
        var context = application.run(args);
        com.gode.desktop.DesktopProcessLifetime.watch(context);
    }
}
