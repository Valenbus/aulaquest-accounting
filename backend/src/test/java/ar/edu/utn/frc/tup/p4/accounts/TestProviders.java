package ar.edu.utn.frc.tup.p4.accounts;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.Map;

/** ObjectProvider doubles for services that resolve optional ports lazily. */
final class TestProviders {

    private TestProviders() {
    }

    static <T> ObjectProvider<T> of(Class<T> type, T bean) {
        return new StaticListableBeanFactory(Map.of("bean", bean)).getBeanProvider(type);
    }

    static <T> ObjectProvider<T> empty(Class<T> type) {
        return new StaticListableBeanFactory().getBeanProvider(type);
    }
}
