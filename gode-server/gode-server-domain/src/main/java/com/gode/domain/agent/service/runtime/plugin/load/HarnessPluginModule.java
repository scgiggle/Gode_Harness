package com.gode.domain.agent.service.runtime.plugin.load;

/** Trusted classpath SPI. Declare implementation in META-INF/services; factories are still activated by config.
 * This does not download packages or load arbitrary paths from model input. */
@FunctionalInterface
public interface HarnessPluginModule {
    void register(PluginCatalog catalog);
}
