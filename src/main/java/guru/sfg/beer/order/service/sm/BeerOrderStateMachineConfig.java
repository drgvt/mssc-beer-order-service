/*
 * BeerOrderStateMachineConfig — это главная конфигурация («карта маршрутов») машины
 * состояний Spring State Machine, которая описывает все возможные статусы заказа,
 * допустимые переходы между ними по событиям и действия (Action), автоматически
 * запускаемые при этих переходах. Библиотека Spring State Machine на основе этого кода
 * строит в памяти граф переходов и следит, чтобы заказ не нарушал эти правила.
 *
 * SM - stateless
 */
package guru.sfg.beer.order.service.sm;

import guru.sfg.beer.order.service.domain.BeerOrderEventEnum;
import guru.sfg.beer.order.service.domain.BeerOrderStatusEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.statemachine.action.Action;
import org.springframework.statemachine.config.EnableStateMachineFactory;
import org.springframework.statemachine.config.StateMachineConfigurerAdapter;
import org.springframework.statemachine.config.builders.StateMachineStateConfigurer;
import org.springframework.statemachine.config.builders.StateMachineTransitionConfigurer;

import java.util.EnumSet;

/**
 * Created by jt on 11/29/19.
 */
@RequiredArgsConstructor
@Configuration
@EnableStateMachineFactory
public class BeerOrderStateMachineConfig extends StateMachineConfigurerAdapter<BeerOrderStatusEnum, BeerOrderEventEnum> {

    private final Action<BeerOrderStatusEnum, BeerOrderEventEnum>  validateOrderAction;
    private final Action<BeerOrderStatusEnum, BeerOrderEventEnum>  allocateOrderAction;
    private final Action<BeerOrderStatusEnum, BeerOrderEventEnum>  validationFailureAction;
    private final Action<BeerOrderStatusEnum, BeerOrderEventEnum>  allocationFailureAction;
    private final Action<BeerOrderStatusEnum, BeerOrderEventEnum>  deallocateOrderAction;

    /*
     * Этот метод настраивает «список станций» (набор всех состояний) машины состояний:
     * указывает, с какого статуса начинается жизнь заказа (initial(NEW)), загружает все
     * возможные промежуточные статусы из BeerOrderStatusEnum и помечает конечные
     * тупиковые статусы (end(...)), после попадания в которые работа машины состояний
     * для этого заказа окончательно завершается.
     */
    @Override
    public void configure(StateMachineStateConfigurer<BeerOrderStatusEnum, BeerOrderEventEnum> states) throws Exception {
        states.withStates()
                .initial(BeerOrderStatusEnum.NEW)
                .states(EnumSet.allOf(BeerOrderStatusEnum.class))
                .end(BeerOrderStatusEnum.PICKED_UP)
                .end(BeerOrderStatusEnum.DELIVERED)
                .end(BeerOrderStatusEnum.CANCELLED)
                .end(BeerOrderStatusEnum.DELIVERY_EXCEPTION)
                .end(BeerOrderStatusEnum.VALIDATION_EXCEPTION)
                .end(BeerOrderStatusEnum.ALLOCATION_EXCEPTION);
    }

    /*
     * Этот метод настраивает «правила движения» (таблицу переходов) между статусами:
     * он жёстко связывает, из какого текущего статуса (source), по какому событию (event)
     * и в какой новый статус (target) может перейти заказ, а также какое автоматическое
     * действие (action, например отправку сообщения в очередь ActiveMQ) при этом должно
     * выполниться.
     */
    @Override
    public void configure(StateMachineTransitionConfigurer<BeerOrderStatusEnum, BeerOrderEventEnum> transitions) throws Exception {
        // Начинает описание первого внешнего перехода (со сменой статуса)
        transitions.withExternal()
                // Из NEW в VALIDATION_PENDING (ожидание проверки)
                .source(BeerOrderStatusEnum.NEW).target(BeerOrderStatusEnum.VALIDATION_PENDING)
                // По событию VALIDATE_ORDER
                .event(BeerOrderEventEnum.VALIDATE_ORDER)
                // Запускает действие отправки заказа на проверку в пивоварню
                .action(validateOrderAction)
                // Добавляет следующий переход
                .and().withExternal()
                // Из VALIDATION_PENDING в VALIDATED (проверен)
                .source(BeerOrderStatusEnum.VALIDATION_PENDING).target(BeerOrderStatusEnum.VALIDATED)
                // По событию VALIDATION_PASSED (проверка пройдена)
                .event(BeerOrderEventEnum.VALIDATION_PASSED)
                // Добавляет следующий переход
                .and().withExternal()
                // Из VALIDATION_PENDING в CANCELLED (отменён)
                .source(BeerOrderStatusEnum.VALIDATION_PENDING).target(BeerOrderStatusEnum.CANCELLED)
                // По событию CANCEL_ORDER (отмена заказа)
                .event(BeerOrderEventEnum.CANCEL_ORDER)
                // Добавляет следующий переход
                .and().withExternal()
                // Из VALIDATION_PENDING в VALIDATION_EXCEPTION (ошибка проверки)
                .source(BeerOrderStatusEnum.VALIDATION_PENDING).target(BeerOrderStatusEnum.VALIDATION_EXCEPTION)
                // По событию VALIDATION_FAILED (проверка провалена)
                .event(BeerOrderEventEnum.VALIDATION_FAILED)
                // Запускает действие при провале валидации
                .action(validationFailureAction)
                // Добавляет следующий переход
                .and().withExternal()
                // Из VALIDATED в ALLOCATION_PENDING (ожидание резерва на складе)
                .source(BeerOrderStatusEnum.VALIDATED).target(BeerOrderStatusEnum.ALLOCATION_PENDING)
                // По событию ALLOCATE_ORDER
                .event(BeerOrderEventEnum.ALLOCATE_ORDER)
                // Запускает действие отправки заказа на склад для резервирования
                .action(allocateOrderAction)
                // Добавляет следующий переход
                .and().withExternal()
                // Из VALIDATED в CANCELLED (отменён)
                .source(BeerOrderStatusEnum.VALIDATED).target(BeerOrderStatusEnum.CANCELLED)
                // По событию CANCEL_ORDER (отмена заказа)
                .event(BeerOrderEventEnum.CANCEL_ORDER)
                // Добавляет следующий переход
                .and().withExternal()
                // Из ALLOCATION_PENDING в ALLOCATED (зарезервирован / готов к выдаче)
                .source(BeerOrderStatusEnum.ALLOCATION_PENDING).target(BeerOrderStatusEnum.ALLOCATED)
                // По событию ALLOCATION_SUCCESS (успешно зарезервирован)
                .event(BeerOrderEventEnum.ALLOCATION_SUCCESS)
                // Добавляет следующий переход
                .and().withExternal()
                // Из ALLOCATION_PENDING в ALLOCATION_EXCEPTION (ошибка резервирования)
                .source(BeerOrderStatusEnum.ALLOCATION_PENDING).target(BeerOrderStatusEnum.ALLOCATION_EXCEPTION)
                // По событию ALLOCATION_FAILED (сбой резервирования)
                .event(BeerOrderEventEnum.ALLOCATION_FAILED)
                // Запускает действие при сбое резервирования
                .action(allocationFailureAction)
                // Добавляет следующий переход
                .and().withExternal()
                // Из ALLOCATION_PENDING в CANCELLED (отменён)
                .source(BeerOrderStatusEnum.ALLOCATION_PENDING).target(BeerOrderStatusEnum.CANCELLED)
                // По событию CANCEL_ORDER (отмена заказа)
                .event(BeerOrderEventEnum.CANCEL_ORDER)
                // Добавляет следующий переход
                .and().withExternal()
                // Из ALLOCATION_PENDING в PENDING_INVENTORY (ожидание пополнения запасов)
                .source(BeerOrderStatusEnum.ALLOCATION_PENDING).target(BeerOrderStatusEnum.PENDING_INVENTORY)
                // По событию ALLOCATION_NO_INVENTORY (не хватило пива на складе)
                .event(BeerOrderEventEnum.ALLOCATION_NO_INVENTORY)
                // Добавляет следующий переход
                .and().withExternal()
                // Из ALLOCATED в PICKED_UP (выдан клиенту)
                .source(BeerOrderStatusEnum.ALLOCATED).target(BeerOrderStatusEnum.PICKED_UP)
                // По событию BEERORDER_PICKED_UP (клиент забрал заказ)
                .event(BeerOrderEventEnum.BEERORDER_PICKED_UP)
                // Добавляет следующий переход
                .and().withExternal()
                // Из ALLOCATED в CANCELLED (отменён после резервирования)
                .source(BeerOrderStatusEnum.ALLOCATED).target(BeerOrderStatusEnum.CANCELLED)
                // По событию CANCEL_ORDER (отмена заказа)
                .event(BeerOrderEventEnum.CANCEL_ORDER)
                // Запускает действие возврата зарезервированных банок обратно на склад
                .action(deallocateOrderAction);
    }
}
