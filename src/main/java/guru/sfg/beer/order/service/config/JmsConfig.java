package guru.sfg.beer.order.service.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.support.converter.MappingJackson2MessageConverter;
import org.springframework.jms.support.converter.MessageConverter;
import org.springframework.jms.support.converter.MessageType;

/**
 * Created by jt on 2019-07-20.
 */
@Configuration
public class JmsConfig {
    // Очередь, куда order-service отправляет заказ на проверку в beer-service (существуют ли такие сорта пива)
    public static final String VALIDATE_ORDER_QUEUE = "validate-order";
    // Очередь, откуда order-service читает ответ от beer-service: прошёл заказ проверку или нет
    public static final String VALIDATE_ORDER_RESPONSE_QUEUE = "validate-order-response";
    // Очередь, куда order-service отправляет проверенный заказ на склад (inventory-service) для резервирования банок
    public static final String ALLOCATE_ORDER_QUEUE = "allocate-order";
    // Очередь, откуда order-service читает ответ от склада: хватило ли пива или возникла нехватка/ошибка
    public static final String ALLOCATE_ORDER_RESPONSE_QUEUE = "allocate-order-response";
    // Очередь, куда order-service отправляет уведомление о техническом сбое при резервировании заказа
    public static final String ALLOCATE_FAILURE_QUEUE = "allocation-failure";
    // Очередь, куда order-service отправляет команду складу вернуть зарезервированные банки обратно при отмене заказа
    public static final String DEALLOCATE_ORDER_QUEUE = "deallocate-order" ;

    @Bean // Serialize message content to json using TextMessage
    public MessageConverter jacksonJmsMessageConverter(ObjectMapper objectMapper) {
        MappingJackson2MessageConverter converter = new MappingJackson2MessageConverter();
        converter.setTargetType(MessageType.TEXT);
        converter.setTypeIdPropertyName("_type");
        converter.setObjectMapper(objectMapper);
        return converter;
    }
}
