package com.getjobs.worker.job51;

import com.getjobs.application.service.Job51Service;
import com.getjobs.worker.utils.JobUtils;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.getjobs.worker.utils.DeliveryPage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.function.Consumer;
import java.util.HashSet;
import java.util.Set;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;
import java.util.function.Supplier;

/**
 * @author loks666
 * 项目链接: <a href="https://github.com/loks666/get_jobs">https://github.com/loks666/get_jobs</a>
 * 前程无忧自动投递简历 - Playwright版本
 */
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class Job51 {

    // 显式setter，避免对 Lombok 的依赖导致编译问题
    @Setter
    private Page page;

    @Setter
    private Job51Config config;

    @Setter
    private ProgressCallback progressCallback;

    @Setter
    private Supplier<Boolean> shouldStopCallback;

    private final Job51Service job51Service;
    private final Set<Long> confirmed = new HashSet<>();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern APPLY = Pattern.compile("^(立即)?(投递|申请)(简历|职位)?$");
    @Getter
    private int currentPageNum;

    private static final int DEFAULT_MAX_PAGE = 50;
    private static final String BASE_URL = "https://we.51job.com/pc/search?";

    /**
     * 进度回调接口
     */
    @FunctionalInterface
    public interface ProgressCallback {
        void accept(String message, Integer current, Integer total);
    }

    /**
     * 准备工作：加载配置、初始化数据
     */
    public void prepare() {
        confirmed.clear();
    }

    /**
     * 执行投递任务
     * @return 投递数量
     */
    public int execute() {
        Consumer<Response> listener = this::saveSearchResults;
        page.onResponse(listener);
        try {
            for (String keyword : config.getKeywords()) {
                if (shouldStop()) break;
                String url = BASE_URL + JobUtils.appendListParam("jobArea", config.getJobArea())
                        + JobUtils.appendListParam("salary", config.getSalary())
                        + "&keyword=" + DeliveryPage.encode(keyword);
                page.navigate(url, new Page.NavigateOptions()
                        .setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED));
                deliverResults();
            }
            return confirmed.size();
        } catch (IllegalStateException error) {
            throw new IllegalStateException("51job 已确认 " + confirmed.size() + " 个。" + error.getMessage(), error);
        } finally {
            page.offResponse(listener);
        }
    }

    private void saveSearchResults(Response response) {
        if (response.status() != 200 || !response.url().contains("/api/job/search-pc")
                || !"GET".equals(response.request().method())) return;
        try {
            job51Service.parseAndPersistJob51SearchJson(response.text());
        } catch (Exception error) {
            log.warn("保存 51job 搜索结果失败", error);
        }
    }

    private void deliverResults() {
        Locator cards = page.locator(".joblist-item-job, .joblist-item:not(:has(.joblist-item-job))");
        for (currentPageNum = 1; currentPageNum <= DEFAULT_MAX_PAGE && !shouldStop(); currentPageNum++) {
            if (!DeliveryPage.awaitResults(page, cards)) return;
            if (page.locator("span.login.loginBtnClick:visible").count() > 0) {
                throw new IllegalStateException("请在 51job 搜索页重新登录");
            }
            int count = cards.count();
            int recognized = 0;
            for (int i = 0; i < count && !shouldStop(); i++) {
                Locator card = cards.nth(i);
                Long id = jobId(card);
                if (id == null) continue;
                Locator button = card.locator("button.apply:visible, button.btn-apply:visible").first();
                if (!button.isVisible()) continue;
                recognized++;
                if (confirmed.contains(id) || !button.isEnabled() || !APPLY.matcher(button.innerText().trim()).matches()) continue;
                if (progressCallback != null) progressCallback.accept(
                        "51job 第 " + currentPageNum + " 页，已确认 " + confirmed.size() + " 个", i + 1, count);
                if (shouldStop()) return;
                DeliveryPage.apply(page, button);
                confirmed.add(id);
                job51Service.markDelivered(id);
                PlaywrightUtil.sleep(1);
            }
            if (recognized == 0 && !shouldStop()) throw new IllegalStateException("未识别职位编号或投递按钮，请检查登录和职位列表");
            if (shouldStop() || currentPageNum == DEFAULT_MAX_PAGE ||
                    !DeliveryPage.advance(page, page.locator(".el-pagination .btn-next, .bottom-page .next").first(),
                            cards.locator(".joblist-item-jobname, .jname"))) return;
        }
    }

    private Long jobId(Locator card) {
        try {
            String id = card.getAttribute("data-jobid");
            if (id == null) id = card.getAttribute("data-job-id");
            if (id == null) {
                String metadata = card.getAttribute("sensorsdata");
                if (metadata != null) id = JSON.readTree(metadata).path("jobId").asText();
            }
            if (id != null && id.matches("[1-9][0-9]*")) return Long.valueOf(id);
        } catch (Exception invalid) {
            log.debug("无法解析 51job 职位编号", invalid);
        }
        return null;
    }

    private boolean shouldStop() {
        return shouldStopCallback != null && Boolean.TRUE.equals(shouldStopCallback.get());
    }
}
