package com.getjobs.worker;

import com.getjobs.application.service.Job51Service;
import com.getjobs.application.service.LiepinService;
import com.getjobs.application.service.ZhilianService;
import com.getjobs.worker.job51.Job51;
import com.getjobs.worker.job51.Job51Config;
import com.getjobs.worker.liepin.Liepin;
import com.getjobs.worker.liepin.LiepinConfig;
import com.getjobs.worker.zhilian.ZhiLian;
import com.getjobs.worker.zhilian.ZhilianConfig;
import com.microsoft.playwright.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Offline fixtures. Run with PLATFORM_DOM_TEST=true and Chrome installed. */
@EnabledIfEnvironmentVariable(named = "PLATFORM_DOM_TEST", matches = "true")
class PlatformDeliveryDomTest {
    static Playwright playwright;
    static Browser browser;
    BrowserContext context;
    Page page;

    @BeforeAll static void launch() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                .setChannel("chrome").setHeadless(true).setChromiumSandbox(true));
    }

    @AfterAll static void closeBrowser() {
        if (browser != null) browser.close();
        if (playwright != null) playwright.close();
    }

    @BeforeEach void open() {
        context = browser.newContext(new Browser.NewContextOptions().setOffline(true));
        page = context.newPage();
    }

    @AfterEach void close() { context.close(); }

    void serve(String html) {
        context.route("**/*", route -> route.fulfill(new Route.FulfillOptions()
                .setContentType("text/html; charset=utf-8").setBody(html)));
    }

    Job51 job51(Job51Service service) {
        Job51 worker = new Job51(service);
        Job51Config config = new Job51Config();
        config.setKeywords(List.of("C++ & Java"));
        worker.setConfig(config);
        worker.setPage(page);
        worker.prepare();
        return worker;
    }

    @Test void explicitJobResultsAndRealNextButton() {
        serve("""
            <div class="joblist-item"><div class="joblist-item-job" sensorsdata='{"jobId":"17"}'>
              <div class="ick" onclick="window.wrong=true"></div>
              <span class="joblist-item-jobname">A</span>
              <button class="btn apply" onclick="this.textContent='已投递'">投递</button>
            </div></div>
            <div class="el-pagination"><button class="btn-next" onclick="
              document.querySelector('.joblist-item-job').dataset.jobid='18';
              document.querySelector('span').textContent='B';
              document.querySelector('.apply').textContent='投递';
              this.disabled=true">next</button></div>
            """);
        Job51Service service = mock(Job51Service.class);
        assertEquals(2, job51(service).execute());
        verify(service).markDelivered(17L);
        verify(service).markDelivered(18L);
        assertNull(page.evaluate("window.wrong"));
        assertEquals("C++ & Java", page.evaluate("new URL(location.href).searchParams.get('keyword')"));
    }

    @Test void failedResultDoesNotCountAsSent() {
        serve("""
            <div class="joblist-item-job" data-jobid="19">
              <button class="btn apply" onclick="document.querySelector('p').hidden=false">投递</button>
            </div>
            <p class="el-message" hidden>投递失败，已达上限</p>
            """);
        Job51Service service = mock(Job51Service.class);
        assertThrows(IllegalStateException.class, job51(service)::execute);
        verify(service, never()).markDelivered(anyLong());
    }

    @Test void liepinSwitchesSharedDetailBeforeReadingChatButton() {
        serve("""
            <div class="job-list-item">
              <div class="job-card-pc-container search-job-card" data-tlg-scm="cid=1_111&ctype=1">A</div>
              <div class="job-card-pc-container search-job-card" data-tlg-scm="cid=1_222&ctype=1"
                   onclick="document.querySelector('aside').dataset.jobId='222';document.querySelector('button').innerText='继续沟通'">B</div>
            </div>
            <aside data-job-id="111"><button onclick="document.title='sent'">聊一聊</button></aside>
            """);
        Liepin worker = new Liepin();
        LiepinConfig config = new LiepinConfig();
        config.setKeywords(List.of("产品经理"));
        worker.setPage(page);
        worker.setConfig(config);
        assertTrue(worker.inspectSearch().contains("[聊一聊, 继续沟通]"));
        assertNotEquals("sent", page.title());
    }

    @Test void liepinPreviewFindsHoverButtonWithoutSending() {
        serve("""
            <div class="job-card-pc-container" onmouseover="this.querySelector('button').hidden=false">
              <div class="recruiter-info-box">招聘</div>
              <button hidden onclick="document.title='sent'">聊一聊</button>
            </div>
            """);
        Liepin worker = new Liepin();
        LiepinConfig config = new LiepinConfig();
        config.setKeywords(List.of("产品经理"));
        worker.setPage(page);
        worker.setConfig(config);
        assertTrue(worker.inspectSearch().contains("聊一聊"));
        assertNotEquals("sent", page.title());
    }

    @Test void liepinSinglePageNeedsNoPagination() {
        serve("""
            <div class="jobCardPcContainer" data-tlg-ext='{"jobId":"26"}'>
              <button onclick="document.querySelector('header').hidden=false">聊一聊</button>
            </div>
            <header hidden class="__im_basic__header-wrap">chat</header>
            """);
        Liepin worker = new Liepin();
        LiepinService service = mock(LiepinService.class);
        ReflectionTestUtils.setField(worker, "liepinService", service);
        LiepinConfig config = new LiepinConfig();
        config.setKeywords(List.of("产品经理"));
        worker.setPage(page);
        worker.setConfig(config);
        assertEquals(1, worker.execute());
        verify(service).markDelivered(26L);
    }

    ZhiLian zhilian(ZhilianService service) {
        ZhiLian worker = new ZhiLian(service);
        ZhilianConfig config = new ZhilianConfig();
        config.setKeywords(List.of("产品经理"));
        config.setCityCode("489");
        worker.setPage(page);
        worker.setConfig(config);
        worker.prepare();
        return worker;
    }

    @Test void zhilianCountsConfirmedApplicationsOnly() {
        serve("""
            <div class="positionlist__item">
              <a href="/jobdetail/abc.htm">产品经理</a>
              <button onclick="this.textContent='已申请'">立即申请</button>
            </div>
            <div class="joblist-box__item">
              <a href="/jobdetail/xyz.htm">产品经理</a>
              <button>已投递</button>
            </div>
            """);
        ZhilianService service = mock(ZhilianService.class);
        assertEquals(1, zhilian(service).execute());
        verify(service).markDeliveredByJobId("abc");
        verify(service, never()).markDeliveredByJobId("xyz");
    }

    @Test void verificationStopsInsteadOfReportingZero() {
        serve("<title>Security Verification</title>");
        ZhilianService service = mock(ZhilianService.class);
        var error = assertThrows(IllegalStateException.class, zhilian(service)::execute);
        assertTrue(error.getMessage().contains("人工验证"));
        verifyNoInteractions(service);
    }

    @Test void emptyPageDoesNotClickRecommendations() {
        serve("<p>暂无职位</p><button onclick='window.wrong=true'>立即投递</button>");
        assertEquals(0, job51(mock(Job51Service.class)).execute());
        assertNull(page.evaluate("window.wrong"));
    }
}
