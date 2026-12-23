package com.getjobs.worker.utils;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.TimeoutError;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Common checks for the visible recruitment tabs. Never interact with a verification prompt. */
public final class DeliveryPage {
    private DeliveryPage() {}

    public static String encode(String keyword) {
        return URLEncoder.encode(keyword.trim(), StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static void checkAccess(Page page) {
        String title = page.title();
        if (title.contains("Security Verification") || title.contains("安全验证") ||
                page.locator(".waf-nc-title:visible, .geetest_panel:visible, .nc-container:visible, " +
                        ".captcha-container:visible, .verify-wrap:visible").count() > 0) {
            throw new IllegalStateException("请在当前招聘网站的浏览器标签页完成人工验证后再试");
        }
        if (title.contains("用户登录") || page.url().matches("https?://[^/]+/(login|signin)([/?#].*)?")) {
            throw new IllegalStateException("登录已失效，请在程序打开的浏览器中重新登录");
        }
    }

    public static boolean awaitResults(Page page, Locator cards) {
        Locator empty = page.getByText(java.util.regex.Pattern.compile(
                "暂无相关职位|没有符合条件的职位|没有找到相关职位|暂无符合条件|没有找到符合|未找到相关职位|暂无职位"));
        checkAccess(page);
        try {
            page.waitForCondition(() -> cards.first().isVisible() || empty.first().isVisible(),
                    new Page.WaitForConditionOptions().setTimeout(15_000));
        } catch (TimeoutError timeout) {
            checkAccess(page);
            throw new IllegalStateException("未加载到职位列表，请检查登录、验证提示或网站页面变化", timeout);
        }
        return !empty.first().isVisible() && cards.first().isVisible();
    }

    private static final String FEEDBACK = ".el-message:visible, .el-dialog:visible, .van-toast:visible, " +
            ".successContent:visible, .deliver-dialog:visible, .a-job-apply-workflow:visible, " +
            ".el-message-box:visible, [role=alert]:visible, .toast:visible";

    /** Only count an explicit result for this click. Never confirm extra recommended positions. */
    public static void apply(Page page, Locator button) {
        checkAccess(page);
        Locator success = page.locator(FEEDBACK).filter(new Locator.FilterOptions()
                .setHasText(java.util.regex.Pattern.compile("投递成功|申请成功|成功投递|简历已投递"))).first();
        Locator blocked = page.locator(FEEDBACK).filter(new Locator.FilterOptions()
                .setHasText(java.util.regex.Pattern.compile("上限|今日投递太多|明天再来|失败|验证|请先登录|选择简历|成功\\s*0"))).first();
        if (success.isVisible() || blocked.isVisible()) {
            throw new IllegalStateException("页面仍有投递提示，请先核对并处理");
        }
        button.click(new Locator.ClickOptions().setTimeout(5000));
        try {
            page.waitForCondition(() -> blocked.isVisible() || success.isVisible() ||
                    button.allTextContents().stream().anyMatch(text -> text.matches(".*已(投递|申请).*")),
                    new Page.WaitForConditionOptions().setTimeout(8000));
        } catch (TimeoutError timeout) {
            checkAccess(page);
            throw new IllegalStateException("未确认本次投递结果，已停止。请检查平台投递记录或待处理弹窗", timeout);
        }
        if (blocked.isVisible()) throw new IllegalStateException("平台提示限制、失败或需要确认，请检查当前浏览器标签页");
        if (success.isVisible()) {
            Locator close = success.locator(".el-dialog__headerbtn:visible, img[title='close-icon']:visible, " +
                    ".van-popup__close-icon:visible, .el-message__closeBtn:visible").first();
            if (close.isVisible()) close.click(new Locator.ClickOptions().setTimeout(2000));
            try {
                success.waitFor(new Locator.WaitForOptions()
                        .setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN).setTimeout(4000));
            } catch (TimeoutError ignored) {
                // A persistent dialog will block the next action.
            }
        }
    }

    /** A click alone is not evidence of pagination. Do not submit the same page twice. */
    public static boolean advance(Page page, Locator next, Locator titles) {
        if (!next.isVisible() || next.isDisabled() || "true".equals(next.getAttribute("aria-disabled"))
                || String.valueOf(next.getAttribute("class")).contains("disabled")) return false;
        List<String> before = titles.allTextContents();
        if (before.isEmpty()) throw new IllegalStateException("无法确认当前职位列表，已停止翻页");
        next.click(new Locator.ClickOptions().setTimeout(5000));
        try {
            page.waitForCondition(() -> {
                List<String> after = titles.allTextContents();
                return !after.isEmpty() && !after.equals(before) && !after.getFirst().isBlank()
                        && (after.size() >= before.size() || !after.getFirst().equals(before.getFirst()));
            }, new Page.WaitForConditionOptions().setTimeout(10_000));
        } catch (TimeoutError timeout) {
            checkAccess(page);
            throw new IllegalStateException("未确认翻页成功，为避免重复投递已停止", timeout);
        }
        return true;
    }
}
