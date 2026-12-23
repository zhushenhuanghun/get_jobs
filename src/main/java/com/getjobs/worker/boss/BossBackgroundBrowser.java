package com.getjobs.worker.boss;

import com.google.gson.JsonObject;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;

import java.util.UUID;

/** One reusable detail tab in the same Chrome profile as the search page. */
final class BossBackgroundBrowser implements AutoCloseable {
    private Page detail;

    Page detailFor(Page listing) {
        if (detail != null && !detail.isClosed()) return detail;
        String marker = "about:blank#job-" + UUID.randomUUID();
        CDPSession session = listing.context().newCDPSession(listing);
        try {
            JsonObject params = new JsonObject();
            params.addProperty("url", marker);
            params.addProperty("background", true);
            JsonObject target = session.send("Target.getTargetInfo").getAsJsonObject("targetInfo");
            if (target.has("browserContextId")) params.add("browserContextId", target.get("browserContextId"));
            String id = session.send("Target.createTarget", params).get("targetId").getAsString();
            try {
                listing.waitForCondition(() -> {
                    for (Page tab : listing.context().pages()) {
                        if (marker.equals(tab.url())) {
                            detail = tab;
                            return true;
                        }
                    }
                    return false;
                }, new Page.WaitForConditionOptions().setTimeout(5000));
                return detail;
            } catch (RuntimeException failure) {
                JsonObject close = new JsonObject();
                close.addProperty("targetId", id);
                session.send("Target.closeTarget", close);
                throw failure;
            }
        } catch (PlaywrightException e) {
            throw new NeedsUserAction("无法创建后台标签页，请关闭“复用后台标签页”后重试。", e);
        } finally {
            session.detach();
        }
    }

    @Override public void close() {
        if (detail != null && !detail.isClosed()) {
            try { detail.close(); } catch (PlaywrightException ignored) {}
        }
        detail = null;
    }

    static final class NeedsUserAction extends IllegalStateException {
        NeedsUserAction(String reason) { super(reason); }
        NeedsUserAction(String reason, Throwable cause) { super(reason, cause); }
    }
}
