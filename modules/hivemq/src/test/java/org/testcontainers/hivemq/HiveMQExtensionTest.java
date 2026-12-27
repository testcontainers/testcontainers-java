package org.testcontainers.hivemq;

import com.hivemq.extension.sdk.api.ExtensionMain;
import org.junit.jupiter.api.Test;
import org.testcontainers.hivemq.util.MyExtension;

import java.net.URL;
import java.net.URLClassLoader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class HiveMQExtensionTest {

    @Test
    void builder_classDoesNotImplementExtensionMain_exception() {
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> HiveMQExtension.builder().mainClass(HiveMQExtensionTest.class));
    }

    @Test
    void builder_bootstrapClass_exception() {
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> HiveMQExtension.builder().mainClass(String.class));
    }

    @Test
    void builder_mainClassFromAnotherClassLoader_accepted() throws Exception {
        // The extension and its SDK come from a classloader that Testcontainers' own classloader
        // doesn't delegate to, as in an application server or a build tool plugin.
        URL[] urls = {
            ExtensionMain.class.getProtectionDomain().getCodeSource().getLocation(),
            MyExtension.class.getProtectionDomain().getCodeSource().getLocation(),
        };
        try (URLClassLoader isolated = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            Class<?> mainClass = isolated.loadClass(MyExtension.class.getName());
            assertThat(mainClass).isNotSameAs(MyExtension.class);

            assertThat(HiveMQExtension.builder().mainClass(mainClass)).isNotNull();
        }
    }
}
