package ar.edu.utn.frc.tup.p4.controllers;

import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.stereotype.Controller;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RequestMapping;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Finds every controller of the service by reading the class files, without a
 * Spring context: most controllers sit behind a flag that is off by default,
 * so a context would not show them all.
 */
final class ControllerScan {

    /** The only controller outside the private path: the platform health check. */
    static final Class<?> PUBLIC_CONTROLLER = PublicHealthController.class;

    private static final String CLASS_FILES = "classpath*:ar/edu/utn/frc/tup/p4/**/*.class";

    private ControllerScan() {
    }

    /**
     * Every controller class of src/main, in a stable order. The class files
     * are read one by one instead of using Spring's component scanner: that
     * one evaluates {@code @ConditionalOnProperty} and would skip every
     * controller whose flag is off.
     * @return the classes annotated with Controller, directly or through RestController
     */
    static List<Class<?>> allControllers() {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        MetadataReaderFactory readers = new CachingMetadataReaderFactory(resolver);
        List<Class<?>> controllers = new ArrayList<>();
        Path mainClasses = mainClasses();
        try {
            for (Resource resource : resolver.getResources(CLASS_FILES)) {
                // Some tests declare a controller of their own (a probe), and libraries such as the
                // authz-starter share the package from a jar: neither is an endpoint of the service.
                if (!resource.isFile() || !resource.getFile().toPath().startsWith(mainClasses)) {
                    continue;
                }
                MetadataReader reader = readers.getMetadataReader(resource);
                if (isController(reader.getAnnotationMetadata())) {
                    controllers.add(ClassUtils.resolveClassName(reader.getClassMetadata().getClassName(),
                            ControllerScan.class.getClassLoader()));
                }
            }
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        controllers.sort(Comparator.comparing(Class::getName));
        return controllers;
    }

    /**
     * Every controller behind the private path: all but the public health check.
     * @return the private controllers
     */
    static List<Class<?>> privateControllers() {
        return allControllers().stream().filter(type -> !PUBLIC_CONTROLLER.equals(type)).toList();
    }

    /**
     * The methods of a controller that answer a request, including the ones it
     * inherits from a base class or an interface.
     * @param controller controller class
     * @return its handler methods
     */
    static List<Method> handlerMethods(Class<?> controller) {
        ReflectionUtils.MethodFilter mapped =
                method -> AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class);
        return MethodIntrospector.selectMethods(controller, mapped).stream()
                .sorted(Comparator.comparing(Method::getName))
                .toList();
    }

    // Where the build left the classes of src/main, whatever the build tool or the IDE calls that folder.
    private static Path mainClasses() {
        try {
            return Path.of(PUBLIC_CONTROLLER.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    // RestController carries Controller as a meta-annotation, and so does a composed annotation.
    private static boolean isController(AnnotationMetadata metadata) {
        String controller = Controller.class.getName();
        return metadata.hasAnnotation(controller) || metadata.hasMetaAnnotation(controller);
    }
}
