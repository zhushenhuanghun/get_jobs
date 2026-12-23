package com.getjobs.worker.service;

import com.getjobs.application.service.ConfigService;
import com.getjobs.worker.boss.Boss;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BossBackgroundDeliveryTest {
    @Test
    void closedLoginBrowserCannotTriggerVisibleRelaunch() {
        PlaywrightManager manager = mock(PlaywrightManager.class);
        ConfigService config = mock(ConfigService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<Boss> bosses = mock(ObjectProvider.class);
        BossJobService service = new BossJobService(manager, config, bosses);
        var events = new ArrayList<JobProgressMessage>();

        service.executeDelivery(events::add, true);

        verify(manager, never()).ensureReady();
        verifyNoInteractions(config, bosses);
        assertFalse(service.isRunning());
        assertTrue(events.getLast().getMessage().contains("登录窗口已关闭"));
    }
}
