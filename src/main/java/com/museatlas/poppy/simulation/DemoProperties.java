package com.museatlas.poppy.simulation;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("poppy.demo")
public record DemoProperties(boolean autoRun, boolean exitAfterRun, String userGoal) {
}
