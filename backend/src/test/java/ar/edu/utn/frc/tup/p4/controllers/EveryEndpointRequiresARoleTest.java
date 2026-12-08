package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Capa 1 de la autorizacion: ningun endpoint de negocio queda sin
 * {@code @PreAuthorize} que nombre un rol. Sin la anotacion, o con una que deje
 * pasar a cualquiera, a un endpoint le alcanza con que el pedido traiga una
 * identidad cualquiera. La unica ruta sin rol es el health check publico de la
 * plataforma.
 */
class EveryEndpointRequiresARoleTest {

    private static final String PRIVATE_PATH = "${app.api.private-path";

    @Test
    void everyPrivateHandlerDeclaresWhoMayCallIt() {
        List<String> withoutRole = new ArrayList<>();
        int handlers = 0;
        for (Class<?> controller : ControllerScan.privateControllers()) {
            for (Method handler : ControllerScan.handlerMethods(controller)) {
                handlers++;
                if (!declaresRole(controller, handler)) {
                    withoutRole.add(controller.getSimpleName() + "." + handler.getName());
                }
            }
        }

        assertEquals(List.of(), withoutRole,
                "Handlers without a @PreAuthorize that names a role, or a person route without @RequirePermission");
        // Si el escaneo dejara de encontrar controllers, el test pasaria sin revisar nada.
        assertTrue(handlers >= 18, "Only " + handlers + " handlers found: the scan is not seeing the controllers");
    }

    @Test
    void everyPrivateControllerHangsFromThePrivatePath() {
        List<String> outside = new ArrayList<>();
        for (Class<?> controller : ControllerScan.privateControllers()) {
            // La ruta de un handler se suma a la de su clase: alcanza con mirar la clase.
            RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
            String[] paths = mapping == null ? new String[0] : mapping.path();
            if (paths.length == 0) {
                outside.add(controller.getSimpleName() + " -> (no base path)");
            }
            for (String path : paths) {
                if (!path.startsWith(PRIVATE_PATH)) {
                    outside.add(controller.getSimpleName() + " -> " + path);
                }
            }
        }

        assertEquals(List.of(), outside, "Controllers outside app.api.private-path");
    }

    @Test
    void anExpressionThatLetsAnyoneInIsNotARole() {
        assertTrue(namesARole("hasRole('ADMIN')"));
        assertTrue(namesARole("hasAnyRole('MS', 'ADMIN')"));
        assertTrue(namesARole("denyAll()"));
        assertFalse(namesARole("permitAll()"));
        assertFalse(namesARole("isAuthenticated()"));
        assertFalse(namesARole("hasRole('ADMIN') or permitAll()"));
    }

    @Test
    void theOnlyControllerWithoutRolesIsThePublicHealthCheck() {
        List<Method> handlers = ControllerScan.handlerMethods(ControllerScan.PUBLIC_CONTROLLER);

        assertEquals(1, handlers.size(), "The public path only serves the platform health check");
        assertEquals("ping", handlers.get(0).getName());
    }

    @Test
    void theScanSeesTheControllersAndNotTheErrorHandlers() {
        List<Class<?>> controllers = ControllerScan.allControllers();

        assertTrue(controllers.contains(ControllerScan.PUBLIC_CONTROLLER));
        assertFalse(controllers.stream().anyMatch(type ->
                AnnotatedElementUtils.hasAnnotation(type, RestControllerAdvice.class)), controllers.toString());
    }

    // En el metodo o en la clase: una anotacion de clase cubre todos sus handlers. Una ruta de
    // persona dice "una persona, nunca un servicio" y el permiso que exige va en @RequirePermission:
    // sin el, AccountingPermissions.PERSON dejaria pasar a cualquier persona.
    private static boolean declaresRole(Class<?> controller, Method handler) {
        PreAuthorize onHandler = AnnotatedElementUtils.findMergedAnnotation(handler, PreAuthorize.class);
        PreAuthorize declared = onHandler != null
                ? onHandler : AnnotatedElementUtils.findMergedAnnotation(controller, PreAuthorize.class);
        if (declared == null) {
            return false;
        }
        if (AccountingPermissions.PERSON.equals(declared.value())
                || ("(" + ServiceScopes.SERVICE_WITH_ACCOUNT_READ + ") or " + AccountingPermissions.PERSON)
                .equals(declared.value())) {
            return AnnotatedElementUtils.hasAnnotation(handler, RequirePermission.class)
                    || AnnotatedElementUtils.hasAnnotation(controller, RequirePermission.class);
        }
        return namesARole(declared.value());
    }

    // Pide un rol, o no deja pasar a nadie. permitAll() e isAuthenticated() dejan pasar a cualquiera.
    private static boolean namesARole(String expression) {
        if (expression.contains("permitAll") || expression.contains("isAuthenticated")) {
            return false;
        }
        return expression.contains("hasRole(") || expression.contains("hasAnyRole(")
                || "denyAll()".equals(expression.trim());
    }
}
