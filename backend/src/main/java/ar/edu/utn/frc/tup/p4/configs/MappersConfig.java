package ar.edu.utn.frc.tup.p4.configs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.modelmapper.Conditions;
import org.modelmapper.ModelMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ModelMapper and ObjectMapper configuration class.
 */
@Configuration
public class MappersConfig {

    /**
     * The ModelMapper bean by default.
     * @return the ModelMapper by default.
     */
    @Bean
    public ModelMapper modelMapper() {
        return new ModelMapper();
    }

    /**
     * The ModelMapper bean to merge objects.
     * @return the ModelMapper to use in updates.
     */
    @Bean("mergerMapper")
    public ModelMapper mergerMapper() {
        ModelMapper mapper =  new ModelMapper();
        mapper.getConfiguration()
                .setPropertyCondition(Conditions.isNotNull());
        return mapper;
    }

    // Este mapper arma los payloads que van al outbox y de ahi a Kafka. Sin
    // desactivar WRITE_DATES_AS_TIMESTAMPS, un Instant sale como numero epoch
    // (1788705182.000000000) y los consumidores esperan texto ISO-8601. REST no
    // pasa por aca: Spring MVC usa Jackson 3.
    // SNAKE_CASE: contratos-kafka v8 pide el sobre y el payload en snake_case. Los
    // records siguen en camelCase y este mapper los escribe y los lee con el
    // nombre de cable.
    /**
     * The ObjectMapper bean.
     * @return the ObjectMapper with ISO-8601 dates and snake_case names.
     */
    @Bean
    public ObjectMapper objectMapper() {
        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        objectMapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        return objectMapper;
    }

}
