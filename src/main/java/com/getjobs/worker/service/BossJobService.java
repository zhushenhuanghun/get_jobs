package com.getjobs.worker.service;

import com.getjobs.application.service.ConfigService;
import com.getjobs.worker.boss.Boss;

import com.getjobs.worker.boss.BossConfig;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Boss直聘任务服务
 * 管理Boss平台的投递任务执行和状态
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BossJobService implements JobPlatformService {
    private static final String PLATFORM = "boss";

    private final PlaywrightManager playwrightManager;
    private final ConfigService configService;
    private final ObjectProvider<Boss> bossProvider;

    // 任务运行状态
    private volatile boolean isRunning = false;
    private volatile boolean runningInBackground;
    // 停止标志
    private volatile boolean shouldStop = false;
    // 本次任务的开始时间（毫秒），用于判断任务是不是卡死了
    private volatile long runningSince = 0L;

    @Override
    public void executeDelivery(Consumer<JobProgressMessage> progressCallback) {
        executeDelivery(progressCallback, false);
    }

    public void executeDelivery(Consumer<JobProgressMessage> progressCallback, boolean background) {
        if (isRunning) {
            progressCallback.accept(JobProgressMessage.warning(PLATFORM, "任务已在运行中"));
            return;
        }

        try {
            progressCallback.accept(JobProgressMessage.info(PLATFORM, "检查浏览器状态..."));
            // 两种标签页模式都复用原来的登录窗口。
            if (!playwrightManager.isInitialized()) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM,
                        "登录窗口已关闭。请重新启动 Get Jobs 并登录 BOSS。"));
                return;
            }

            // 获取Boss页面实例
            Page page = playwrightManager.getBossPage();
            if (page == null) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "Boss页面未初始化"));
                return;
            }

            // 检查是否已登录
            if (!playwrightManager.isLoggedIn(PLATFORM)) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "请先登录Boss直聘"));
                return;
            }

            // 通过校验后再标记运行
            runningInBackground = background;
            isRunning = true;
            shouldStop = false;
            runningSince = System.currentTimeMillis();

            // 暂停后台登录监控，避免与投递流程并发访问同一Page
            playwrightManager.pauseBossMonitoring();

            // 加载配置（统一从 boss_config 专表读取）
            BossConfig config = configService.getBossConfig();
            progressCallback.accept(JobProgressMessage.info(PLATFORM, "配置加载成功"));

            progressCallback.accept(JobProgressMessage.info(PLATFORM,
                    playwrightManager.isPlaywrightBusy() ? "浏览器正在处理其他操作，等待开始 BOSS 任务…" : "准备在已登录的 Chrome 中搜索…"));

            // 创建Boss实例并执行投递
            Boss.ProgressCallback bossCallback = (message, current, total) -> {
                if (current != null && total != null) {
                    progressCallback.accept(JobProgressMessage.progress(PLATFORM, message, current, total));
                } else {
                    progressCallback.accept(JobProgressMessage.info(PLATFORM, message));
                }
            };

            Boss boss = bossProvider.getObject();
            boss.setBackground(background);
            boss.setConfig(config);
            boss.setProgressCallback(bossCallback);
            boss.setShouldStopCallback(this::shouldStop);
            boss.prepare();

            // 整个投递流程必须跑在 Playwright 专用线程上。
            // 原来跑在 ForkJoinPool 上，会和 scheduling-1 的登录监控同时操作同一条
            // Playwright 连接，导航被打断报 net::ERR_ABORTED，整个任务直接挂掉。
            int deliveredCount = playwrightManager.runDelivery("BOSS直聘", () -> {
                if (shouldStop) return 0;
                if (page.isClosed()) throw new IllegalStateException("项目 BOSS 选项卡已关闭，请重新启动 Get Jobs");
                boss.setPage(page);
                return boss.execute();
            });

            if (shouldStop) {
                progressCallback.accept(JobProgressMessage.info(PLATFORM,
                        "任务已结束，已按要求停止，共发起" + deliveredCount + "个聊天。"));
            } else if (deliveredCount == 0) {
                progressCallback.accept(JobProgressMessage.warning(PLATFORM,
                    "任务已结束，发起0个聊天。请检查搜索结果、筛选条件及已沟通岗位。"));
            } else {
                progressCallback.accept(JobProgressMessage.success(PLATFORM,
                    String.format("投递任务完成，共发起%d个聊天", deliveredCount)));
            }
        } catch (Exception e) {
            log.error("Boss投递任务执行失败", e);
            progressCallback.accept(JobProgressMessage.error(PLATFORM, "投递失败: " + e.getMessage()));
        } finally {
            isRunning = false;
            shouldStop = false;
            runningSince = 0L;
            // 恢复后台登录监控
            try {
                playwrightManager.resumeBossMonitoring();
            } catch (Exception ignored) {}
        }
    }

    public String inspectSearch() {
        if (!playwrightManager.isLoggedIn(PLATFORM)) throw new IllegalStateException("请先登录 BOSS");
        Boss boss = bossProvider.getObject();
        boss.setConfig(configService.getBossConfig());
        return playwrightManager.runDelivery("BOSS 搜索检查", () -> {
            boss.setPage(playwrightManager.getBossPage());
            return boss.inspectSearch();
        });
    }

    @Override
    public void stopDelivery() {
        if (!isRunning) {
            return;
        }
        log.info("收到停止Boss投递任务的请求");
        shouldStop = true;
        // 只允许当前任务退出后复位，防止旧任务继续发送。
    }

    /** 任务已经跑了多久（毫秒）；没在跑返回 0 */
    public long runningForMillis() {
        long since = runningSince;
        return since == 0L ? 0L : System.currentTimeMillis() - since;
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new HashMap<>();
        status.put("platform", PLATFORM);
        status.put("isRunning", isRunning);
        status.put("background", isRunning && runningInBackground);
        status.put("isLoggedIn", playwrightManager.isLoggedIn(PLATFORM));
        return status;
    }

    @Override
    public String getPlatformName() {
        return PLATFORM;
    }

    @Override
    public boolean isRunning() {
        return isRunning;
    }

    /**
     * 检查是否应该停止
     * 供Boss.java调用
     */
    public boolean shouldStop() {
        return shouldStop;
    }

    
}
