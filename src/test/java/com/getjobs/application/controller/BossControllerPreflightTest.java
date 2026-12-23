package com.getjobs.application.controller;

import com.getjobs.application.entity.BossConfigEntity;
import com.getjobs.application.service.BossService;
import com.getjobs.application.service.CookieService;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.BossJobService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BossControllerPreflightTest {
    @Test
    void emptyKeywordsCannotStartDelivery() {
        BossJobService jobService = mock(BossJobService.class);
        PlaywrightManager playwright = mock(PlaywrightManager.class);
        BossService bossService = mock(BossService.class);
        BossController controller = new BossController(jobService, playwright, mock(CookieService.class), bossService);
        BossConfigEntity config = new BossConfigEntity();
        config.setKeywords("[]");
        config.setCityCode("杭州");

        when(playwright.isLoggedIn("boss")).thenReturn(true);
        when(bossService.getFirstConfig()).thenReturn(config);
        when(bossService.parseListString("[]")).thenReturn(List.of());

        var result = controller.startBoss(true);

        assertEquals(HttpStatus.BAD_REQUEST, result.getStatusCode());
        assertEquals("missing_keywords", result.getBody().get("status"));
        assertFalse((Boolean) result.getBody().get("success"));
        verifyNoInteractions(jobService);
    }
}
