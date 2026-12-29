package com.planet.evolution;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.planet.evolution.api.ChatController;
import com.planet.evolution.gameplay.DiplomacyIntrigueService;
import com.planet.evolution.service.SaveService;
import com.planet.evolution.simulation.AiStrategist;
import com.planet.evolution.simulation.EvolutionEngine;

/** 确保 Spring Boot 上下文完整启动且无循环依赖（不触碰本地存档文件）。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PlanetEvolutionContextTest {

    @MockitoBean
    private SaveService saveService;

    @Autowired
    private ApplicationContext context;

    @Test
    void contextLoadsWithoutCircularDependency() {
        assertNotNull(context);
        assertNotNull(context.getBean(EvolutionEngine.class));
        assertNotNull(context.getBean(DiplomacyIntrigueService.class));
        assertNotNull(context.getBean(ChatController.class));
        assertNotNull(context.getBean(AiStrategist.class));
    }
}
