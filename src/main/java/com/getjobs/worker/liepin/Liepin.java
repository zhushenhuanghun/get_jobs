package com.getjobs.worker.liepin;

import com.getjobs.application.service.LiepinService;
import com.getjobs.application.entity.LiepinEntity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.getjobs.worker.utils.DeliveryPage;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

// 移除保存页面源码相关的导入
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;

import static com.getjobs.worker.liepin.Locators.*;


/**
 * @author loks666
 * 项目链接: <a href="https://github.com/loks666/get_jobs">https://github.com/loks666/get_jobs</a>
 */
@Slf4j
@Component
@Scope("prototype")
public class Liepin {
    static {
        // 在类加载时就设置日志文件名，确保Logger初始化时能获取到正确的属性
        System.setProperty("log.name", "liepin");
    }

    private static final int MAX_PAGES = 50;
    private final List<String> resultList = new ArrayList<>();
    private final List<LiepinEntity> lastApiEntities = new ArrayList<>();
    private final java.util.function.Consumer<Response> searchListener = this::onSearchResponse;
    @Setter
    private LiepinConfig config;
    @Getter
    private Date startDate;
    @Setter
    private Page page;
    @Autowired
    private LiepinService liepinService;

    public interface ProgressCallback {
        void onProgress(String message, Integer current, Integer total);
    }

    @Setter
    private ProgressCallback progressCallback;
    @Setter
    private Supplier<Boolean> shouldStopCallback;

    public void prepare() {
        this.startDate = new Date();
        this.resultList.clear();

    }

    private void onSearchResponse(Response response) {
        String url = response.url();
        if (response.status() == 200 && url.contains("com.liepin.searchfront4c.pc-search-job")
                && !url.contains("pc-search-job-cond-init")) {
            try {
                parseAndPersistLiepinData(response.text());
            } catch (Exception error) {
                log.warn("保存猎聘搜索结果失败", error);
            }
        }
    }

    public int execute() {
        if (page == null) {
            throw new IllegalStateException("Liepin.page 未设置");
        }
        if (config == null) {
            throw new IllegalStateException("Liepin.config 未设置");
        }

        prepare();
        page.bringToFront();
        page.onResponse(searchListener);
        try {
            for (String keyword : config.getKeywords()) {
                if (shouldStop()) break;
                submit(keyword);
            }
            return resultList.size();
        } finally {
            page.offResponse(searchListener);
        }
    }

    // ========== 解析接口JSON并保存到数据库 ==========
    private void parseAndPersistLiepinData(String json) {
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(json);
            // 兼容两种结构：data.data.jobCardList 或 data.jobCardList
            JsonNode cardList = root.path("data").path("data").path("jobCardList");
            if (!cardList.isArray()) {
                cardList = root.path("data").path("jobCardList");
            }
            if (!cardList.isArray()) {
                return;
            }
            lastApiEntities.clear();
            for (JsonNode item : cardList) {
                JsonNode job = item.path("job");
                JsonNode comp = item.path("comp");
                JsonNode recruiter = item.path("recruiter");

                Long jobId = readLong(job.path("jobId"));
                if (jobId == null) {
                    continue;
                }

                LiepinEntity entity = new LiepinEntity();
                entity.setJobId(jobId);
                entity.setJobTitle(readText(job.path("title")));
                entity.setJobLink(readText(job.path("link")));
                entity.setJobSalaryText(readText(job.path("salary")));
                entity.setJobArea(readText(job.path("dq")));
                entity.setJobEduReq(readText(job.path("requireEduLevel")));
                entity.setJobExpReq(readText(job.path("requireWorkYears")));
                entity.setJobPublishTime(readText(job.path("refreshTime")));

                entity.setCompId(readLong(comp.path("compId")));
                entity.setCompName(readText(comp.path("compName")));
                entity.setCompIndustry(readText(comp.path("compIndustry")));
                entity.setCompScale(readText(comp.path("compScale")));

                entity.setHrId(readText(recruiter.path("recruiterId")));
                entity.setHrName(readText(recruiter.path("recruiterName")));
                entity.setHrTitle(readText(recruiter.path("recruiterTitle")));
                entity.setHrImId(readText(recruiter.path("imId")));

                // 缓存到内存供页面投递显示使用（避免从页面读取文本）
                lastApiEntities.add(entity);
            }
            // 批量持久化：仅不存在时插入，默认 delivered=0
            try {
                liepinService.insertSnapshotsIfNotExistsBatch(lastApiEntities);
            } catch (Exception e) {
                log.warn("批量保存猎聘岗位数据失败: {}", e.getMessage());
            }
        } catch (Exception e) {
            log.warn("解析猎聘JSON失败: {}", e.getMessage());
        }
    }

    private String readText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        String v = node.asText();
        return (v == null || v.isEmpty()) ? null : v;
    }

    private Long readLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        try {
            if (node.isNumber()) {
                long v = node.asLong();
                return v == 0 ? null : v;
            }
            if (node.isTextual()) {
                String t = node.asText();
                if (t == null || t.isEmpty()) return null;
                long v = Long.parseLong(t.trim());
                return v == 0 ? null : v;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private String safeText(String s) {
        if (s == null) return null;
        return s.replaceAll("\n", " ").replaceAll("【 ", "[").replaceAll(" 】", "]");
    }

    private boolean shouldStop() {
        return shouldStopCallback != null && Boolean.TRUE.equals(shouldStopCallback.get());
    }

    private void info(String msg) {
        if (progressCallback != null) {
            progressCallback.onProgress(msg, null, null);
        } else {
            log.info(msg);
        }
    }

    private void submit(String keyword) {
        // 清洗关键词：去掉前后引号与多余空白
        String cleanKeyword = keyword == null ? "" : keyword.replace("\"", "").trim();
        lastApiEntities.clear();
        page.navigate(getSearchUrl() + "&key=" + DeliveryPage.encode(cleanKeyword),
                new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED));
        Locator cards = page.locator(JOB_CARDS);
        for (int i = 1; i <= MAX_PAGES && !shouldStop(); i++) {
            if (!DeliveryPage.awaitResults(page, cards)) return;
            Locator close = page.locator(SUBSCRIBE_CLOSE_BTN).first();
            if (close.isVisible()) close.click(new Locator.ClickOptions().setTimeout(2000));
            info("猎聘正在处理第 " + i + " 页，已确认 " + resultList.size() + " 个聊天");
            submitJob();
            if (shouldStop() || i == MAX_PAGES) break;
            lastApiEntities.clear();
            Locator next = page.locator(NEXT_PAGE).first();
            if (!DeliveryPage.advance(page, next, cards.locator("[class*='jobTitleBox'], .job-title"))) break;
        }
    }

    private String getSearchUrl() {
        String baseUrl = "https://www.liepin.com/zhaopin/?";
        StringBuilder sb = new StringBuilder(baseUrl);
        // 直接拼接参数，参数为空则忽略
        if (config.getCityCode() != null && !config.getCityCode().isEmpty()) {
            sb.append("city=").append(config.getCityCode()).append("&");
            sb.append("dq=").append(config.getCityCode()).append("&");
        }
        if (config.getSalary() != null && !config.getSalary().isEmpty()) {
            sb.append("salary=").append(config.getSalary()).append("&");
        }
        sb.append("currentPage=0");
        return sb.toString();
    }

    private static final java.util.regex.Pattern CHAT_TEXT = java.util.regex.Pattern.compile(
            "^\\s*(聊一聊|立即沟通|继续聊|继续沟通|已沟通|立即聊聊|聊聊|立即联系)\\s*$");

    // 双栏版只有右侧详情提供沟通入口。必须核对职位编号，防止点到上一个职位。
    private Locator detailChat(Locator card) {
        Long id = extractJobIdFromCard(card);
        if (id == null) return null;
        Locator contact = page.getByText(CHAT_TEXT).filter(new Locator.FilterOptions().setVisible(true));
        if (!matchesDetail(contact, id)) {
            card.evaluate("el => el.click()");
            try {
                page.waitForCondition(() -> matchesDetail(contact, id),
                        new Page.WaitForConditionOptions().setTimeout(4000));
            } catch (com.microsoft.playwright.TimeoutError ignored) {
                DeliveryPage.checkAccess(page);
                return null;
            }
        }
        return contact;
    }

    private boolean matchesDetail(Locator contact, long id) {
        if (contact.count() != 1) return false;
        return Boolean.TRUE.equals(contact.evaluate("""
                (el,id) => {
                  if (el.closest('.job-list-item')) return false;
                  for (let node=el; node && node!==document.body; node=node.parentElement) {
                    if (node.querySelector('.job-list-item')) break;
                    for (const value of [node.dataset.tlgExt,node.dataset.tlgScm,node.dataset.jobId]) {
                      if (!value) continue;
                      let str;
                      try { str=decodeURIComponent(value); } catch { continue; }
                      if (str===id) return true;
                      const match=str.match(/(?:jobId["']?[:=]["']?|cid=1_)([0-9]+)/i);
                      if (match) return match[1]===id;
                    }
                    const links=[...node.querySelectorAll('a[href*="/job/"]')];
                    if (links.length===1 && links[0].pathname.endsWith('/job/'+id+'.shtml')) return true;
                  }
                  return false;
                }
                """, Long.toString(id)));
    }

    private Locator chatButton(Locator card) {
        if (isSplitCard(card)) return detailChat(card);
        Locator candidate = card.getByText(CHAT_TEXT).first();
        if (candidate.isVisible()) return candidate;
        Locator recruiter = card.locator(".recruiter-info-box, [class*='recruiterInfoBox'], " +
                ".job-card-right-box, .jobCardRightBox, [class*='recruiter-info'], " +
                "[data-tlg-elem-id*='recruiter'], [class*='job-card-right'], [class*='job-right']").first();
        Locator target = recruiter.isVisible() ? recruiter : card;
        // React 展开沟通按钮后直接使用，避免在后台标签页等待鼠标移动超时。
        target.dispatchEvent("mouseover");
        target.dispatchEvent("mouseenter");
        try {
            candidate.waitFor(new Locator.WaitForOptions().setTimeout(500));
        } catch (com.microsoft.playwright.TimeoutError pending) {
            try {
                target.hover(new Locator.HoverOptions().setTimeout(3000));
                candidate.waitFor(new Locator.WaitForOptions().setTimeout(1500));
            } catch (com.microsoft.playwright.TimeoutError ignored) {
                return candidate.isVisible() ? candidate : null;
            }
        }
        return candidate;
    }

    private boolean isSplitCard(Locator card) {
        return Boolean.TRUE.equals(card.evaluate(
                "el => el.matches('.job-list-item .search-job-card') && !el.querySelector('button,.recruiter-info-box')"));
    }

    public String inspectSearch() {
        if (config.getKeywords().isEmpty()) throw new IllegalStateException("请先保存猎聘搜索关键词");
        page.bringToFront();
        String keyword = config.getKeywords().getFirst().replace("\"", "").trim();
        page.navigate(getSearchUrl() + "&key=" + DeliveryPage.encode(keyword),
                new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED)
                        .setTimeout(25000));
        Locator cards = page.locator(JOB_CARDS);
        if (!DeliveryPage.awaitResults(page, cards)) return "当前搜索没有职位";
        Locator close = page.locator(SUBSCRIBE_CLOSE_BTN).first();
        if (close.isVisible()) close.click(new Locator.ClickOptions().setTimeout(2000));
        int count = cards.count();
        int checked = Math.min(3, count);
        List<String> buttons = new ArrayList<>();
        for (int i = 0; i < checked; i++) {
            Locator button = chatButton(cards.nth(i));
            buttons.add(button == null ? "没有可见沟通按钮" : button.innerText().trim());
        }
        if (buttons.stream().allMatch("没有可见沟通按钮"::equals)) {
            log.info("猎聘未找到沟通按钮：{}", cards.first().evaluate("""
                    card => ({ visible: document.visibilityState,
                      action: [...document.querySelectorAll('[data-tlg-elem-id*="chat"], .recruiter-info-box,button')]
                          .filter(el=>/聊|沟通|联系|投递/.test(el.textContent)||el.dataset.tlgElemId?.includes('chat'))
                          .slice(0,6).map(el=>({label:el.innerText?.trim().match(/^(立即沟通|聊一聊|继续沟通|立即投递|投递简历|沟通|打招呼|立即聊聊|聊聊|继续聊|联系TA|马上聊|立即联系)$/)?.[0],
                              ancestors:[el,el.parentElement,el.parentElement?.parentElement,el.parentElement?.parentElement?.parentElement]
                                  .filter(Boolean).map(n=>[n.className,n.dataset.tlgElemId,!!n.dataset.tlgScm,!!n.dataset.tlgExt])})),
                      buttons: card.querySelectorAll('button').length })
                    """));
            throw new IllegalStateException("猎聘识别到 " + count + " 个职位，未找到可用的沟通入口，请检查页面。");
        }
        return "猎聘识别到 " + count + " 个职位，前 " + checked + " 个职位的沟通入口为 " + buttons;
    }

    private void submitJob() {
        Locator cards = page.locator(JOB_CARDS);
        int count = cards.count();
        int missing = 0;
        int existing = 0;
        for (int i = 0; i < count && !shouldStop(); i++) {
            info("猎聘正在检查第 " + (i + 1) + "/" + count + " 个职位，已发起 " + resultList.size() + " 个聊天");
            Locator card = cards.nth(i);
            Locator button;
            try {
                button = chatButton(card);
            } catch (com.microsoft.playwright.TimeoutError timeout) {
                button = null;
            }
            if (button == null || !button.isEnabled()) {
                missing++;
                if (missing == 5 && i == 4 && cards.locator(
                        ".recruiter-info-box, .jobCardRightBox, [data-tlg-elem-id*='chat'], button").count() == 0) {
                    DeliveryPage.checkAccess(page);
                    throw new IllegalStateException("猎聘前 5 个职位均未显示沟通入口，已停止本次任务。请检查页面是否有登录或验证提示。");
                }
                continue;
            }
            String label = button.innerText().trim();
            Long id = extractJobIdFromCard(card);
            if (!List.of("聊一聊", "立即沟通", "立即聊聊", "聊聊", "立即联系").contains(label)) {
                existing++;
                continue;
            }
            if (shouldStop()) return;
            DeliveryPage.checkAccess(page);
            Locator header = page.locator(CHAT_HEADER).first();
            if (header.isVisible()) throw new IllegalStateException("猎聘聊天窗口未关闭，请关闭后再试");
            if (isSplitCard(card) && (id == null || !matchesDetail(button, id))) {
                throw new IllegalStateException("猎聘详情已变化，无法确认对应职位，已停止。");
            }
            button.click(new Locator.ClickOptions().setTimeout(5000));
            try {
                header.waitFor(new Locator.WaitForOptions().setTimeout(6000));
            } catch (com.microsoft.playwright.TimeoutError timeout) {
                DeliveryPage.checkAccess(page);
                throw new IllegalStateException("未确认猎聘聊天已打开，请检查登录或验证提示", timeout);
            }
            resultList.add(label);
            if (id != null) liepinService.markDelivered(id);
            Locator close = page.locator(CHAT_CLOSE).first();
            if (close.isVisible()) close.click(new Locator.ClickOptions().setTimeout(3000));
        }
        if (count > 0 && missing == count && !shouldStop()) {
            throw new IllegalStateException("本页 " + count + " 个职位均未出现可用沟通按钮，请检查猎聘登录和页面提示");
        }
        if (existing > 0) info("猎聘本页已跳过 " + existing + " 个已沟通职位");
    }

    // 从岗位卡片的 data 属性中提取 jobId（兼容 lastApiEntities 缺失场景）
    private Long extractJobIdFromCard(Locator card) {
        try {
            // 新版页面：jobId 在"聊一聊"容器的 data-tlg-ext 里（%7B%22jobId%22%3A%22...）
            Locator chatBox = card.locator("[data-tlg-elem-id='c_pc_search_job_listcard_chat_btn']");
            if (chatBox.count() > 0) {
                String chatExt = chatBox.first().getAttribute("data-tlg-ext");
                if (chatExt != null && !chatExt.isEmpty()) {
                    String decoded = java.net.URLDecoder.decode(chatExt, java.nio.charset.StandardCharsets.UTF_8);
                    String id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(decoded).path("jobId").asText(null);
                    if (id != null && !id.isEmpty()) {
                        return Long.parseLong(id);
                    }
                }
            }
        } catch (Exception ignore) {}
        try {
            String ext = card.getAttribute("data-tlg-ext");
            if (ext != null && !ext.isEmpty()) {
                try {
                    String decoded = java.net.URLDecoder.decode(ext, java.nio.charset.StandardCharsets.UTF_8);
                    com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(decoded);
                    String jobIdStr = node.path("jobId").asText(null);
                    if (jobIdStr != null && !jobIdStr.isEmpty()) {
                        return Long.parseLong(jobIdStr);
                    }
                } catch (Exception ignore) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\\\\"jobId\\\\\":\\\\\"(\\d+)\\\\\"").matcher(ext);
                    if (m.find()) {
                        return Long.parseLong(m.group(1));
                    }
                }
            }
            String scm = card.getAttribute("data-tlg-scm");
            if (scm != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:jobId=|cid=1_)(\\d+)").matcher(scm);
                if (m.find()) {
                    return Long.parseLong(m.group(1));
                }
            }
        } catch (Exception ignore) {}
        return null;
    }
}
