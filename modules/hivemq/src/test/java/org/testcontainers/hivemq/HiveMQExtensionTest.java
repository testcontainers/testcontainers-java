package org.testcontainers.hivemq;

import com.hivemq.extension.sdk.api.ExtensionMain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.hivemq.util.MyExtension;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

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

    @Test
    void createExtension_mainClassOnlyVisibleToItsOwnClassLoader_packaged(@TempDir Path classes) throws Exception {
        // Neither Testcontainers' classloader nor the context classloader can see these classes.
        Path source = classes.resolve("isolated/IsolatedExtension.java");
        Files.createDirectories(source.getParent());
        Files.write(
            source,
            Collections.singletonList(
                "package isolated;\n" +
                "import com.hivemq.extension.sdk.api.ExtensionMain;\n" +
                "import com.hivemq.extension.sdk.api.parameter.*;\n" +
                "public class IsolatedExtension implements ExtensionMain {\n" +
                "    public void extensionStart(ExtensionStartInput in, ExtensionStartOutput out) { new Helper(); }\n" +
                "    public void extensionStop(ExtensionStopInput in, ExtensionStopOutput out) {}\n" +
                "}\n" +
                "class Helper {}\n"
            ),
            StandardCharsets.UTF_8
        );
        URL sdk = ExtensionMain.class.getProtectionDomain().getCodeSource().getLocation();
        compile(source, new File(sdk.toURI()).getPath());

        URL[] urls = { classes.toUri().toURL(), sdk };
        try (URLClassLoader isolated = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            HiveMQExtension extension = HiveMQExtension
                .builder()
                .id("isolated")
                .name("isolated")
                .version("1.0")
                .mainClass(isolated.loadClass("isolated.IsolatedExtension"))
                .build();

            File extensionDir = extension.createExtension(extension);

            try (ZipFile jar = new ZipFile(new File(extensionDir, "extension.jar"))) {
                List<String> entries = jar.stream().map(ZipEntry::getName).collect(Collectors.toList());
                assertThat(entries).contains("isolated/IsolatedExtension.class", "isolated/Helper.class");
            }
        }
    }

    private static void compile(Path source, String classpath) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int result = compiler.run(
            null,
            null,
            null,
            "-cp",
            classpath,
            "-d",
            source.getParent().getParent().toString(),
            source.toString()
        );
        if (result != 0) {
            throw new IOException("Could not compile " + source);
        }
    }
}
