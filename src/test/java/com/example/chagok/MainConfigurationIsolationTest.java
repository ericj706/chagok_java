package com.example.chagok;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.io.IOException;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.core.io.DefaultResourceLoader;

/** Emulates an IDE launch where compiled tests are also on the application's classpath. */
class MainConfigurationIsolationTest {
    private static final class DefinitionsVerified extends RuntimeException { }

    @Test void applicationScanExcludesCouponTestConfigurationAndRegistersAuditingOnce() {
        verifyApplicationScan(getClass().getClassLoader());
    }

    @Test void ideRuntimeWithTestOutputButNoBootTestDependencyExcludesTestConfiguration() {
        verifyApplicationScan(new IdeRuntimeClassLoader(getClass().getClassLoader()));
    }

    private void verifyApplicationScan(ClassLoader classLoader) {
        AtomicBoolean verified=new AtomicBoolean();
        SpringApplication application=new SpringApplication(new DefaultResourceLoader(classLoader),ChagokApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        application.setLogStartupInfo(false);
        application.addInitializers(context -> context.addBeanFactoryPostProcessor(factory -> {
            assertTrue(factory.containsBeanDefinition("jpaAuditingHandler"));
            assertFalse(Arrays.stream(factory.getBeanDefinitionNames()).anyMatch(name ->
                "com.example.chagok.coupon.FreeCouponPostgresTest$TestApp"
                    .equals(factory.getBeanDefinition(name).getBeanClassName())),
                "The application must not register the coupon test configuration or its mock services");
            verified.set(true);
            // Stop after configuration parsing, before connecting to any DB, Redis or external API.
            throw new DefinitionsVerified();
        }));
        RuntimeException result=assertThrows(RuntimeException.class,()->application.run(
            "--spring.config.import=", "--spring.main.banner-mode=off",
            "--spring.main.allow-bean-definition-overriding=false",
            "--spring.datasource.url=jdbc:postgresql://127.0.0.1:1/auditing_isolation_check",
            "--spring.datasource.username=unused", "--spring.datasource.password=unused",
            "--spring.sql.init.mode=never", "--spring.jpa.hibernate.ddl-auto=none",
            "--app.event.queue-store=memory", "--app.coupon.wallet-cache.enabled=false"));
        assertTrue(verified.get(),()->"Application configuration failed before the isolation check: "+result);
        Throwable cause=result;
        while(!(cause instanceof DefinitionsVerified) && cause.getCause()!=null) cause=cause.getCause();
        assertInstanceOf(DefinitionsVerified.class,cause);
    }

    /** Gradle supplies Boot's test exclusion initializer; an IDE runtime may omit that dependency. */
    private static final class IdeRuntimeClassLoader extends ClassLoader {
        private IdeRuntimeClassLoader(ClassLoader parent) { super(parent); }
        @Override protected Class<?> loadClass(String name,boolean resolve) throws ClassNotFoundException {
            if(name.startsWith("org.springframework.boot.test.")) throw new ClassNotFoundException(name);
            return super.loadClass(name,resolve);
        }
        @Override public URL getResource(String name) {
            return name.startsWith("org/springframework/boot/test/")?null:super.getResource(name);
        }
        @Override public Enumeration<URL> getResources(String name) throws IOException {
            if(name.startsWith("org/springframework/boot/test/")) return Collections.emptyEnumeration();
            var resources=Collections.list(super.getResources(name));
            if(name.equals("META-INF/spring.factories"))
                resources.removeIf(url -> url.toString().contains("spring-boot-test-"));
            return Collections.enumeration(resources);
        }
    }
}
