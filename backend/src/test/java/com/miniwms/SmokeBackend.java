package com.miniwms;

import org.springframework.boot.builder.SpringApplicationBuilder;

/** Starts only from target/test-classes, never included in the released application. */
public class SmokeBackend {
    public static void main(String[] args) {
        new SpringApplicationBuilder(MiniWms.class, FixtureWeChatConfiguration.class).run(args);
        System.out.println("SMOKE_READY");
    }
}
