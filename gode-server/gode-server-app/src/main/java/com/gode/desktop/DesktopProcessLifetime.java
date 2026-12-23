package com.gode.desktop;

import org.springframework.context.ConfigurableApplicationContext;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** 安装版通过父进程的专用 stdin 管道管理后端；开发模式不读取控制台。 */
public final class DesktopProcessLifetime {
    private DesktopProcessLifetime() {}

    public static void watch(ConfigurableApplicationContext context) {
        if (!"true".equals(System.getenv("GODE_DESKTOP_MANAGED"))) return;
        AtomicBoolean closing = new AtomicBoolean();
        Runnable shutdown = () -> {
            if (!closing.compareAndSet(false, true)) return;
            try { context.close(); }
            finally { System.exit(0); }
        };
        long parentPid = Long.parseLong(System.getenv("GODE_DESKTOP_PARENT_PID"));
        // Windows 的管道关闭行为依宿主而异，同时观察父进程句柄。
        ProcessHandle.of(parentPid).ifPresentOrElse(
                parentProcess -> parentProcess.onExit().thenRun(shutdown), shutdown);
        Thread parent = new Thread(() -> {
            try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = input.readLine()) != null) {
                    if ("shutdown".equals(line)) break;
                }
            } catch (java.io.IOException closed) {
                // 管道关闭也表示桌面宿主已退出，不留下孤立的 Java 进程。
            } finally {
                shutdown.run();
            }
        }, "desktop-parent-lifetime");
        parent.setDaemon(true);
        parent.start();
        System.out.println("[desktop] managed-ready");
    }
}
