package com.getjobs.worker.zhilian;

import com.getjobs.application.entity.ZhilianJobDataEntity;
import com.getjobs.application.service.ZhilianService;
import com.getjobs.worker.utils.DeliveryPage;
import com.getjobs.worker.utils.JobUtils;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;


import java.util.function.Supplier;

/**
 * @author loks666
 * 项目链接: <a href="https://github.com/loks666/get_jobs">https://github.com/loks666/get_jobs</a>
 * 智联招聘自动投递 - Playwright版本
 */
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class ZhiLian {

    @Setter
    private Page page;

    @Setter
    private ZhilianConfig config;

    @Setter
    private ProgressCallback progressCallback;

    @Setter
    private Supplier<Boolean> shouldStopCallback;

    private final java.util.Set<String> confirmed = new java.util.HashSet<>();
    private static final String CARDS = ".joblist-box__item, .positionlist__item:not(:has(.joblist-box__item)), " +
            ".position-card:not(:has(.joblist-box__item))";
    private static final String LINKS = "a.jobinfo__name, a[href*='/jobdetail/']";
    private static final String HOME_URL = "https://www.zhaopin.com/sou/";

    private final ZhilianService zhilianService;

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
        log.info("智联招聘准备工作开始...");
        confirmed.clear();
        log.info("智联招聘准备工作完成");
    }

    /**
     * 执行投递任务
     * @return 投递数量
     */
    public int execute() {
        try {
            for (String keyword : config.getKeywords()) {
                if (shouldStop()) break;
                String url = HOME_URL + "jl" + config.getCityCode() + "/kw" + DeliveryPage.encode(keyword)
                        + "/p1?" + JobUtils.appendParam("sl", config.getSalary());
                sendProgress("正在搜索 " + keyword, null, null);
                page.navigate(url, new Page.NavigateOptions()
                        .setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED));
                DeliveryPage.checkAccess(page);
                Locator cards = page.locator(CARDS);
                for (int number = 1; number <= 50 && !shouldStop(); number++) {
                    if (!DeliveryPage.awaitResults(page, cards)) break;
                    sendProgress("智联第 " + number + " 页，已确认 " + confirmed.size() + " 个", number, 50);
                    deliverCurrentPage(cards);
                    if (shouldStop() || number == 50 || !DeliveryPage.advance(page,
                            page.locator("a.soupager__btn:has-text('下一页'), .soupager__btn--next").first(),
                            cards.locator(LINKS))) break;
                }
            }
            return confirmed.size();
        } catch (IllegalStateException error) {
            throw new IllegalStateException("智联已确认 " + confirmed.size() + " 个。" + error.getMessage(), error);
        }
    }

    private void deliverCurrentPage(Locator cards) {
        int count = cards.count();
        int recognized = 0;
        for (int i = 0; i < count && !shouldStop(); i++) {
            Locator card = cards.nth(i);
            Locator link = card.locator(LINKS).first();
            if (link.count() == 0) continue;
            String href = link.getAttribute("href");
            String id = extractJobIdFromLink(href);
            if (id == null || id.isBlank()) continue;
            recognized++;
            if (confirmed.contains(id)) continue;
            if (!zhilianService.existsByJobId(id)) {
                ZhilianJobDataEntity entity = new ZhilianJobDataEntity();
                entity.setJobId(id);
                entity.setJobTitle(link.innerText());
                entity.setJobLink(href);
                entity.setSalary(safeGetText(card, ".jobinfo__salary"));
                entity.setLocation(safeGetText(card, ".jobinfo__other-info-item > span"));
                entity.setExperience(safeGetText(card, ".jobinfo__other-info-item:nth-child(2)"));
                entity.setDegree(safeGetText(card, ".jobinfo__other-info-item:nth-child(3)"));
                entity.setCompanyName(safeGetText(card, ".companyinfo__name"));
                entity.setDeliveryStatus("未投递");
                zhilianService.insertJob(entity);
            }
            Locator apply = card.locator("button:visible, a.collect-and-apply__btn:visible")
                    .filter(new Locator.FilterOptions().setHasText(java.util.regex.Pattern.compile(
                            "^\\s*(立即|一键|已)?(投递|申请)(简历|职位)?\\s*$"))).first();
            if (!apply.isVisible() || !apply.isEnabled() || apply.innerText().trim().startsWith("已") || shouldStop()) continue;
            DeliveryPage.apply(page, apply);
            confirmed.add(id);
            zhilianService.markDeliveredByJobId(id);
            PlaywrightUtil.sleep(1);
        }
        if (recognized == 0 && !shouldStop()) {
            throw new IllegalStateException("未识别智联职位链接，请核对当前搜索页");
        }
    }

    private String extractJobIdFromLink(String link) {
        if (link == null) return null;
        try {
            int i = link.indexOf("jobdetail/");
            int j = link.lastIndexOf(".htm");
            if (i >= 0 && j > i) {
                return link.substring(i + "jobdetail/".length(), j);
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * 安全获取文本内容
     */
    private String safeGetText(Locator parent, String selector) {
        try {
            Locator element = parent.locator(selector);
            if (element.count() > 0) {
                return element.first().textContent();
            }
        } catch (Exception e) {
            log.debug("获取文本失败: {}", e.getMessage());
        }
        return "";
    }

    private void sendProgress(String message, Integer current, Integer total) {
        if (progressCallback != null) {
            progressCallback.accept(message, current, total);
        }
    }

    /**
     * 检查是否应该停止
     */
    private boolean shouldStop() {
        return shouldStopCallback != null && shouldStopCallback.get();
    }
}
