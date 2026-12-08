package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// #590: an account read outside any organization sees every organization.
// Work that does it on purpose says so with
// OrganizationContext.withoutOrganization; any other one leaves a WARN that
// names its caller, once per read and caller, so the logs list who still
// reads without a scope. Once that list is empty, the WARN becomes an
// exception and the reads fail closed.
/**
 * Warns about account reads that see every organization without saying so.
 */
@Slf4j
@NoArgsConstructor
final class UnscopedAccountReads {

    /** Classes that are not the caller, nor their proxies. */
    private static final List<String> NOT_THE_CALLER = List.of(
            UnscopedAccountReads.class.getName(), JpaStudentAccountRepository.class.getName(),
            "ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountAccessServiceImpl");

    /** Packages of the libraries between the repository and its caller. */
    private static final List<String> LIBRARIES = List.of(
            "org.springframework.", "org.hibernate.", "java.", "jdk.", "sun.", "com.sun.");

    /** Read and caller pairs already reported by this instance. */
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    /**
     * A read that only filters by organization when a scope is open.
     * @param read name of the repository method
     */
    void filteredByOrganization(String read) {
        if (OrganizationContext.current().isEmpty() && !OrganizationContext.isGlobal()) {
            warn(read);
        }
    }

    private void warn(String read) {
        String caller = caller();
        if (reported.add(read + " " + caller)) {
            log.warn("Account read {} sees every organization outside "
                    + "OrganizationContext.withoutOrganization: caller {}", read, caller);
        }
    }

    private static String caller() {
        return StackWalker.getInstance().walk(frames -> frames
                .filter(frame -> isTheCaller(frame.getClassName()))
                .findFirst()
                .map(frame -> frame.getClassName() + "." + frame.getMethodName())
                .orElse("unknown"));
    }

    // A Spring proxy is named after its class plus "$$...".
    private static boolean isTheCaller(String className) {
        return NOT_THE_CALLER.stream().noneMatch(name -> className.equals(name) || className.startsWith(name + "$"))
                && LIBRARIES.stream().noneMatch(className::startsWith);
    }
}
