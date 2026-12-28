package com.planet.evolution.gameplay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** 玩法扩展模块挂载到 {@link com.planet.evolution.simulation.EvolutionEngine} 的生命周期与存档钩子。 */
public interface GameplayTickHook {
    default void onTick(int year) {}
    default void onReset() {}
    default String stateKey() { return null; }
    default Object exportState() { return null; }
    default void importState(JsonNode node, ObjectMapper mapper) {}
}
