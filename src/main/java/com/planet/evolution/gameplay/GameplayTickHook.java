package com.planet.evolution.gameplay;

/** 玩法扩展模块挂载到 {@link com.planet.evolution.simulation.EvolutionEngine} 的生命周期钩子。 */
public interface GameplayTickHook {
    default void onTick(int year) {}
    default void onReset() {}
}
