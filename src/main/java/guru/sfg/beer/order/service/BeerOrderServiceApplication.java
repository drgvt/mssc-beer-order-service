/*
 * mssc-beer-order-service — это микросервис управления заказами клиентов, который
 * принимает новые заказы через REST API, проводит их по жизненному циклу через машину
 * состояний (Spring State Machine), а именно переводит статус заказа по всей цепочке:
 * NEW → VALIDATED → ALLOCATED → PICKED_UP (или CANCELLED при отмене), при этом координируя
 * проверку пива (beer-service) и резервирование или возврат запасов на складе
 * (inventory-service) через очереди ActiveMQ.
 */
package guru.sfg.beer.order.service;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BeerOrderServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(BeerOrderServiceApplication.class, args);
    }
}
