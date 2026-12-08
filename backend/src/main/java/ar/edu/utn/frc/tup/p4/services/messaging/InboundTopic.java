package ar.edu.utn.frc.tup.p4.services.messaging;

/**
 * Topicos de otros dominios que Accounting consume (contratos-kafka v3).
 * Los comandos para Accounting llegan por AccountingTopic.ACCOUNTING_EVENTS.
 */
public enum InboundTopic {

    /** Cursos (Tema 02): matriculas y comisiones. */
    COURSES_EVENTS("courses.events"),

    /** Motor de Desafios: reserva y liquidacion de intentos. */
    CHALLENGES_EVENTS("challenges.events"),

    /** Mercado (Tema 09): compras confirmadas. */
    MARKET_EVENTS("market.events");

    /** Nombre del topico tal como viaja al broker. */
    private final String topic;

    /**
     * Construye el topico con su nombre de broker.
     * @param name nombre del topico tal como viaja al broker
     */
    InboundTopic(String name) {
        this.topic = name;
    }

    /**
     * Devuelve el nombre del topico tal como viaja al broker.
     * @return el nombre del topico
     */
    public String topicName() {
        return topic;
    }
}
