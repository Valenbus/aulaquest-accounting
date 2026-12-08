package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.messaging.FixtureClassLevelListener;
import ar.edu.utn.frc.tup.archfixtures.messaging.FixtureJsonProducer;
import ar.edu.utn.frc.tup.archfixtures.messaging.FixtureRepeatedClassListener;
import ar.edu.utn.frc.tup.archfixtures.messaging.FixtureRepeatedListener;
import ar.edu.utn.frc.tup.archfixtures.messaging.FixtureStringProducer;
import ar.edu.utn.frc.tup.archfixtures.messaging.FixtureTopicListener;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.KafkaListeners;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Kafka: un solo listener por topico y JSON plano con StringSerializer
 * (CLAUDE.md, "Mensajeria"). Dos @KafkaListener del mismo grupo sobre un topico
 * se reparten las particiones y cada uno pierde eventos.
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class MessagingArchTest {

    /**
     * Los unicos listeners: courses.events y challenges.events tienen el suyo
     * (el de challenges.events desde #440, porque espera a Cursos por PAR-12),
     * y accounting.events y market.events pasan por el despacho comun. Un
     * topico nuevo de un solo dueno suma su listener aca, en el mismo PR.
     */
    private static final String[] TOPIC_LISTENERS = {
        ArchitectureRules.BASE_PACKAGE + ".listeners.accounts.CoursesEventsListener",
        ArchitectureRules.BASE_PACKAGE + ".listeners.messaging.InboundEventsListener",
        ArchitectureRules.BASE_PACKAGE + ".listeners.challenges.ChallengeEventsListener",
    };

    /**
     * Los serializadores JSON de spring-kafka (JsonSerializer, JacksonJsonSerde, etc.),
     * que agregan headers de tipo. DelegatingByTypeSerializer, del mismo paquete, se usa
     * para el DLT y no entra.
     */
    private static final DescribedPredicate<JavaClass> SPRING_KAFKA_JSON = DescribedPredicate.describe(
            "a JSON serializer of spring-kafka", javaClass -> javaClass.getPackageName()
                    .equals("org.springframework.kafka.support.serializer")
                    && (javaClass.getSimpleName().startsWith("Json")
                    || javaClass.getSimpleName().startsWith("JacksonJson")));

    @ArchTest
    // Dos @KafkaListener sobre el mismo metodo o clase compilan como un solo
    // @KafkaListeners (anotacion repetible): ArchUnit no desenvuelve el contenedor,
    // asi que cada regla mira las dos.
    static final ArchRule ONLY_THE_TOPIC_LISTENERS_LISTEN = methods()
            .that().areAnnotatedWith(KafkaListener.class).or().areAnnotatedWith(KafkaListeners.class)
            .should().beDeclaredInClassesThat().haveFullyQualifiedName(TOPIC_LISTENERS[0])
            .orShould().beDeclaredInClassesThat().haveFullyQualifiedName(TOPIC_LISTENERS[1])
            .orShould().beDeclaredInClassesThat().haveFullyQualifiedName(TOPIC_LISTENERS[2])
            .because("one listener per topic: courses.events and challenges.events have their own listener, "
                    + "and a shared topic (accounting.events, market.events) is handled by an "
                    + "InboundEventHandler, never by a new @KafkaListener");

    @ArchTest
    static final ArchRule NO_CLASS_LEVEL_LISTENERS = noClasses()
            .should().beAnnotatedWith(KafkaListener.class)
            .orShould().beAnnotatedWith(KafkaListeners.class)
            .because("a class-level @KafkaListener is a second listener on its topic");

    @ArchTest
    static final ArchRule NO_TYPED_JSON_SERIALIZATION = noClasses()
            .should().dependOnClassesThat(SPRING_KAFKA_JSON)
            .because("the bus carries plain JSON with StringSerializer/StringDeserializer, without type "
                    + "headers (contratos-kafka)");

    @Test
    @DisplayName("Un @KafkaListener fuera de los listeners de cada topico no pasa")
    void rejectsANewListener() {
        ArchitectureAssertions.assertViolates(ONLY_THE_TOPIC_LISTENERS_LISTEN, FixtureTopicListener.class);
        ArchitectureAssertions.assertViolates(NO_CLASS_LEVEL_LISTENERS, FixtureClassLevelListener.class);
    }

    @Test
    @DisplayName("Dos @KafkaListener repetidos (el contenedor @KafkaListeners) tampoco pasan")
    void rejectsRepeatedListeners() {
        ArchitectureAssertions.assertViolates(ONLY_THE_TOPIC_LISTENERS_LISTEN, FixtureRepeatedListener.class);
        ArchitectureAssertions.assertViolates(NO_CLASS_LEVEL_LISTENERS, FixtureRepeatedClassListener.class);
    }

    @Test
    @DisplayName("Un serializador JSON de spring-kafka no pasa; el que delega por tipo, si")
    void rejectsTypedJsonSerialization() {
        ArchitectureAssertions.assertViolates(NO_TYPED_JSON_SERIALIZATION, FixtureJsonProducer.class);
        ArchitectureAssertions.assertAccepts(NO_TYPED_JSON_SERIALIZATION, FixtureStringProducer.class);
    }
}
