/*
 * Главная суть всех этих методов — синхронизировать состояние заказа в базе данных с
 * ответами от других микросервисов: они принимают итоги работы пивоварни или склада,
 * переводят заказ на следующий шаг через машину состояний и сохраняют в БД реальное
 * количество отложенного пива.
 *
 * Этот класс — главный оркестратор жизненного цикла заказа, который при каждом
 * шаге (создание, ответы от пивоварни и склада, выдача или отмена) восстанавливает
 * из базы данных машину состояний заказа и отправляет в неё нужное событие для
 * перевода заказа в следующий статус.
 */

package guru.sfg.beer.order.service.services;

import guru.sfg.beer.order.service.domain.BeerOrder;
import guru.sfg.beer.order.service.domain.BeerOrderEventEnum;
import guru.sfg.beer.order.service.domain.BeerOrderStatusEnum;
import guru.sfg.beer.order.service.repositories.BeerOrderRepository;
import guru.sfg.beer.order.service.sm.BeerOrderStateChangeInterceptor;
import guru.sfg.brewery.model.BeerOrderDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.config.StateMachineFactory;
import org.springframework.statemachine.support.DefaultStateMachineContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Created by jt on 11/29/19.
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class BeerOrderManagerImpl implements BeerOrderManager {

    /*
     * Это имя специального заголовка внутри внутреннего сообщения Spring State Machine
     * (Message), в котором передаётся ID заказа (beerOrder.getId()), чтобы перехватчик
     * BeerOrderStateChangeInterceptor и классы действий (Action) могли понять, какой
     * именно заказ нужно достать из базы данных и обновить при смене статуса.
     */
    public static final String ORDER_ID_HEADER = "ORDER_ID_HEADER";

    private final StateMachineFactory<BeerOrderStatusEnum, BeerOrderEventEnum> stateMachineFactory;
    private final BeerOrderRepository beerOrderRepository;
    private final BeerOrderStateChangeInterceptor beerOrderStateChangeInterceptor;

    @Transactional
    @Override
    public BeerOrder newBeerOrder(BeerOrder beerOrder) {
        // Сбрасывает ID, чтобы база данных гарантированно создала новую запись, а не обновила чужую
        /*
         * Потому что метод Spring Data JPA saveAndFlush() проверяет поле @Id сущности:
         * если оно равно null, Hibernate выполняет SQL-запрос INSERT и сам генерирует
         * новый уникальный UUID, а если там уже есть какой-то ID — делает UPDATE
         * существующей строки в базе.
         */
        beerOrder.setId(null);
        // Присваивает заказу начальный статус NEW
        beerOrder.setOrderStatus(BeerOrderStatusEnum.NEW);

        // Сразу сохраняет заказ в БД (saveAndFlush), чтобы он получил сгенерированный UUID до отправки в очередь
        BeerOrder savedBeerOrder = beerOrderRepository.saveAndFlush(beerOrder);
        // Запускает в машине состояний событие VALIDATE_ORDER для отправки заказа на проверку в пивоварню
        sendBeerOrderEvent(savedBeerOrder, BeerOrderEventEnum.VALIDATE_ORDER);
        // Возвращает сохранённый заказ с присвоенным ID
        return savedBeerOrder;
    }

    @Transactional
    @Override
    public void processValidationResult(UUID beerOrderId, Boolean isValid) {
        // Логирует ID заказа и результат проверки от пивоварни
        log.debug("Process Validation Result for beerOrderId: " + beerOrderId + " Valid? " + isValid);

        // Ждёт в цикле, пока в БД появится статус VALIDATION_PENDING (защита от гонки потоков)
        awaitForStatus(beerOrderId, BeerOrderStatusEnum.VALIDATION_PENDING);

        // Ищет заказ в базе данных по его UUID
        Optional<BeerOrder> beerOrderOptional = beerOrderRepository.findById(beerOrderId);

        // Если заказ найден в БД — обрабатывает, иначе логирует ошибку
        beerOrderOptional.ifPresentOrElse(beerOrder -> {
            // Если пивоварня подтвердила, что все сорта пива в заказе существуют
            if(isValid){
                // Отправляет в машину состояний событие успешной проверки (статус станет VALIDATED)
                sendBeerOrderEvent(beerOrder, BeerOrderEventEnum.VALIDATION_PASSED);

                // Ждёт, пока новый статус VALIDATED сохранится в базе данных
                awaitForStatus(beerOrderId, BeerOrderStatusEnum.VALIDATED);

                // Заново достаёт из БД обновлённый заказ со статусом VALIDATED
                BeerOrder validatedOrder = beerOrderRepository.findById(beerOrderId).get();

                // Запускает следующий шаг — отправку заказа на резервирование на склад
                sendBeerOrderEvent(validatedOrder, BeerOrderEventEnum.ALLOCATE_ORDER);

                // Если проверка не пройдена (неверный UPC пива)
            } else {
                // Переводит заказ в финальный статус ошибки валидации (VALIDATION_EXCEPTION)
                sendBeerOrderEvent(beerOrder, BeerOrderEventEnum.VALIDATION_FAILED);
            }
            // Если заказ с таким ID вообще не найден в БД — пишет ошибку в лог
        }, () -> log.error("Order Not Found. Id: " + beerOrderId));
    }


    @Override
    public void beerOrderAllocationPassed(BeerOrderDto beerOrderDto) {
        // Ищет заказ в базе данных по ID из ответа склада
        Optional<BeerOrder> beerOrderOptional = beerOrderRepository.findById(beerOrderDto.getId());

        // Если заказ найден — обновляет его, иначе пишет ошибку в лог
        beerOrderOptional.ifPresentOrElse(beerOrder -> {
            // Отправляет в машину состояний событие успешного резервирования (переводит в ALLOCATED)
            sendBeerOrderEvent(beerOrder, BeerOrderEventEnum.ALLOCATION_SUCCESS);
            // Ждёт, пока новый статус ALLOCATED сохранится в базе данных
            awaitForStatus(beerOrder.getId(), BeerOrderStatusEnum.ALLOCATED);
            // Записывает в строки заказа реальное количество зарезервированных банок со склада
            updateAllocatedQty(beerOrderDto);
            // Если заказ не найден в БД — логирует ошибку
        }, () -> log.error("Order Id Not Found: " + beerOrderDto.getId() ));
    }

    @Override
    public void beerOrderAllocationPendingInventory(BeerOrderDto beerOrderDto) {
        // Ищет заказ в базе данных по ID из ответа склада
        Optional<BeerOrder> beerOrderOptional = beerOrderRepository.findById(beerOrderDto.getId());

        // Если заказ найден — переводит в ожидание запасов, иначе пишет ошибку в лог
        beerOrderOptional.ifPresentOrElse(beerOrder -> {
            // Отправляет в машину состояний событие нехватки пива (переводит в статус PENDING_INVENTORY)
            sendBeerOrderEvent(beerOrder, BeerOrderEventEnum.ALLOCATION_NO_INVENTORY);
            // Ждёт, пока статус PENDING_INVENTORY сохранится в базе данных
            awaitForStatus(beerOrder.getId(), BeerOrderStatusEnum.PENDING_INVENTORY);
            // Сохраняет в строках заказа то частичное количество банок, которое склад успел отложить
            updateAllocatedQty(beerOrderDto);
            // Если заказ не найден в БД — логирует ошибку
        }, () -> log.error("Order Id Not Found: " + beerOrderDto.getId() ));

    }

    private void updateAllocatedQty(BeerOrderDto beerOrderDto) {
        // Достаёт актуальный заказ из базы данных по его ID
        Optional<BeerOrder> allocatedOrderOptional = beerOrderRepository.findById(beerOrderDto.getId());

        // Если заказ найден — обновляет строки, иначе пишет ошибку в лог
        allocatedOrderOptional.ifPresentOrElse(allocatedOrder -> {
            // Перебирает все позиции (строки) заказа из базы данных
            allocatedOrder.getBeerOrderLines().forEach(beerOrderLine -> {
                // Перебирает все позиции заказа из ответа склада (DTO)
                beerOrderDto.getBeerOrderLines().forEach(beerOrderLineDto -> {
                    // Находит совпадение строки заказа по её ID
                    if(beerOrderLine.getId() .equals(beerOrderLineDto.getId())){
                        // Записывает в сущность БД то количество банок, которое реально отложил склад
                        beerOrderLine.setQuantityAllocated(beerOrderLineDto.getQuantityAllocated());
                    }
                });
            });

            // Сразу сохраняет обновлённый заказ и его строки в базу данных
            beerOrderRepository.saveAndFlush(allocatedOrder);
            // Если заказ не найден в БД — логирует ошибку
        }, () -> log.error("Order Not Found. Id: " + beerOrderDto.getId()));
    }


    @Override
    public void beerOrderAllocationFailed(BeerOrderDto beerOrderDto) {
        // Ищет заказ в базе данных по ID из ответа склада
        Optional<BeerOrder> beerOrderOptional = beerOrderRepository.findById(beerOrderDto.getId());

        // Если заказ найден — переводит его в ошибку, иначе пишет в лог
        beerOrderOptional.ifPresentOrElse(beerOrder -> {
            // Отправляет в машину состояний событие сбоя резервирования (переводит в статус ALLOCATION_EXCEPTION)
            sendBeerOrderEvent(beerOrder, BeerOrderEventEnum.ALLOCATION_FAILED);
            // Если заказ с таким ID не найден в БД — логирует ошибку
        }, () -> log.error("Order Not Found. Id: " + beerOrderDto.getId()) );

    }

    @Override
    public void beerOrderPickedUp(UUID id) {
        // Ищет заказ в базе данных по его UUID
        Optional<BeerOrder> beerOrderOptional = beerOrderRepository.findById(id);

        // Если заказ найден — обновляет его статус, иначе пишет ошибку в лог
        beerOrderOptional.ifPresentOrElse(beerOrder -> {
            //do process
            // Отправляет в машину состояний событие выдачи клиенту (переводит заказ в финальный статус PICKED_UP)
            sendBeerOrderEvent(beerOrder, BeerOrderEventEnum.BEERORDER_PICKED_UP);
            // Если заказ с таким ID не найден в БД — логирует ошибку
        }, () -> log.error("Order Not Found. Id: " + id));
    }

    @Override
    public void cancelOrder(UUID id) {
        // Ищет заказ в БД по его UUID; если найден — отменяет, иначе пишет ошибку в лог
        beerOrderRepository.findById(id).ifPresentOrElse(beerOrder -> {
            // Отправляет в машину состояний событие отмены (переводит в CANCELLED и при необходимости возвращает банки на склад)
            sendBeerOrderEvent(beerOrder, BeerOrderEventEnum.CANCEL_ORDER);
            // Если заказ с таким ID не найден в БД — логирует ошибку
        }, () -> log.error("Order Not Found. Id: " + id));
    }

    private void sendBeerOrderEvent(BeerOrder beerOrder, BeerOrderEventEnum eventEnum){
        // Восстанавливает машину состояний для текущего статуса этого заказа
        /*
         * Поскольку Spring State Machine по умолчанию «не помнит» состояние каждого
         * заказа между вызовами и всегда стартует с начального статуса NEW, метод
         * build(beerOrder) создаёт экземпляр машины и принудительно выставляет ей тот
         * статус, который сейчас записан у этого заказа в базе данных (например, VALIDATED),
         *  чтобы она разрешила сделать следующий правильный шаг.
         * Зачем нужна SM, которая ничего не помнит? Она нужна как единый строгий «контролёр
         * правил и действий»: вместо десятков запутанных if-else по всему коду она
         * централизованно гарантирует, что заказ не перескочит через запрещённый этап
         * (например, из NEW сразу в PICKED_UP), и автоматически запускает нужные действия
         * (Action) и сохранение в БД при каждом разрешённом переходе.
         */
        StateMachine<BeerOrderStatusEnum, BeerOrderEventEnum> sm = build(beerOrder);

        // Упаковывает событие (eventEnum) и ID заказа в заголовке в внутреннее сообщение Spring
        Message msg = MessageBuilder.withPayload(eventEnum)
                .setHeader(ORDER_ID_HEADER, beerOrder.getId().toString())
                .build();

        // Отправляет сообщение в машину состояний, запуская переход в новый статус и привязанное действие
        sm.sendEvent(msg);
        /*
         * Сразу после вызова sm.sendEvent(msg) внутри Spring State Machine последовательно
         * срабатывают три класса:
         * 1. BeerOrderStateMachineConfig — сверяет текущий статус заказа и
         *    пришедшее событие со своей таблицей переходов, чтобы разрешить шаг и
         *    определить новый статус.
         * 2. BeerOrderStateChangeInterceptor (метод preStateChange) — перехватывает
         *    сам момент перехода, достаёт заказ из базы по ORDER_ID_HEADER и сохраняет
         *    в БД его новый статус (saveAndFlush).
         * 3. Соответствующий класс из пакета actions (метод execute) — если к этому
         *    переходу привязано действие (например, ValidateOrderAction, AllocateOrderAction
         *    или DeallocateOrderAction), оно запускается и отправляет нужное JMS-сообщение
         *    в очередь ActiveMQ.
         */
    }

    /*
     * Этот вспомогательный метод в цикле (до 10 попыток с паузой 100 мс) опрашивает
     * базу данных, дожидаясь, пока транзакция записи нового статуса заказа (statusEnum)
     * завершится и станет видна в БД, чтобы избежать ошибки гонки потоков между быстрыми
     * JMS-сообщениями.
     */
    private void awaitForStatus(UUID beerOrderId, BeerOrderStatusEnum statusEnum) {

        // Флаг, сигнализирующий о том, что нужный статус найден (или попытки исчерпаны)
        AtomicBoolean found = new AtomicBoolean(false);
        // Счётчик количества проверок (попыток опроса БД)
        AtomicInteger loopCount = new AtomicInteger(0);

        // Крутится в цикле, пока флаг found не станет true
        while (!found.get()) {
            // Если сделано больше 10 попыток (прошла 1 секунда) — принудительно выходит, чтобы не зависнуть навечно
            if (loopCount.incrementAndGet() > 10) {
                found.set(true);
                log.debug("Loop Retries exceeded");
            }

            // Достаёт заказ из БД по ID; если найден — проверяет статус, иначе логирует, что заказ не найден
            beerOrderRepository.findById(beerOrderId).ifPresentOrElse(beerOrder -> {
                // Если текущий статус заказа в БД совпадает с ожидаемым statusEnum
                if (beerOrder.getOrderStatus().equals(statusEnum)) {
                    // Ставит флаг выхода из цикла
                    found.set(true);
                    log.debug("Order Found");
                } else {
                    // Логирует, что статус в БД ещё старый и не успел обновиться
                    log.debug("Order Status Not Equal. Expected: " + statusEnum.name() + " Found: " + beerOrder.getOrderStatus().name());
                }
            }, () -> {
                // Логирует, если запись заказа ещё вообще не видна в БД
                log.debug("Order Id Not Found");
            });

            // Если нужный статус всё ещё не появился в БД
            if (!found.get()) {
                try {
                    log.debug("Sleeping for retry");
                    // Усыпляет текущий поток на 100 миллисекунд перед следующей проверкой БД
                    Thread.sleep(100);
                } catch (Exception e) {
                    // Игнорирует возможное прерывание сна потока
                }
            }
        }
    }

    /*
     * создаёт экземпляр машины состояний, подключает к нему перехватчик для сохранения
     * статусов в БД и принудительно выставляет её в текущий статус заказа, чтобы она была
     * готова обработать следующее событие
     */
    private StateMachine<BeerOrderStatusEnum, BeerOrderEventEnum> build(BeerOrder beerOrder){
        // Запрашивает у фабрики экземпляр машины состояний, привязанный к ID этого заказа
        StateMachine<BeerOrderStatusEnum, BeerOrderEventEnum> sm = stateMachineFactory.getStateMachine(beerOrder.getId());

        // Останавливает машину, чтобы безопасно перенастроить её внутреннее состояние
        sm.stop();

        // Получает доступ к внутренним регионам (веткам) машины состояний для настройки
        sm.getStateMachineAccessor()
                .doWithAllRegions(sma -> {
                    // Подключает перехватчик, который будет автоматически сохранять новый статус заказа в БД при каждом переходе
                    sma.addStateMachineInterceptor(beerOrderStateChangeInterceptor);
                    // Принудительно ставит машину в тот статус, который сейчас записан у заказа в БД (вместо стартового NEW)
                    sma.resetStateMachine(new DefaultStateMachineContext<>(beerOrder.getOrderStatus(), null, null, null));
                });

        // Снова запускает уже настроенную и синхронизированную с БД машину состояний
        sm.start();

        // Возвращает готовую к приёму события машину состояний
        return sm;
    }

}
