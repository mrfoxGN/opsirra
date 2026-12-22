package com.opsirra;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ArchitectureTest {
    @Test void boundaries() {
        var modules = ApplicationModules.of(OpsirraApplication.class);
        modules.getModuleByName("ai").orElseThrow();
        modules.getModuleByName("database").orElseThrow();
        modules.getModuleByName("investigation").orElseThrow();
        modules.getModuleByName("collectors").orElseThrow();
        modules.getModuleByName("reasoning").orElseThrow();
        modules.verify();
    }
}
