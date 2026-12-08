package ar.edu.utn.frc.tup.p4.services.messaging;

// contratos-kafka v3 (Skill Hub, Tema 11): un dominio = un topico.
// Todo lo que publica Accounting va a accounting.events y el consumidor
// distingue el hecho por eventType. Los topicos los crea solo Tema 11:
// TopicCheck avisa al arrancar si todavia no existe en el broker.
/**
 * Topicos a los que publica Accounting.
 * Los topicos de entrada de otros servicios no estan aca: son contrato ajeno.
 */
public enum AccountingTopic {

    /** Unico topico del dominio: hechos de saldo, inventario y respuestas a comandos. */
    ACCOUNTING_EVENTS("accounting.events");

    /** Nombre del topico tal como viaja al broker. */
    private final String topic;

    /**
     * Construye el topico con su nombre de broker.
     * @param name nombre del topico tal como viaja al broker
     */
    AccountingTopic(String name) {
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
