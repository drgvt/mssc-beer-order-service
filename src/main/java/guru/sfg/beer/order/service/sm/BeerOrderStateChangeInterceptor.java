/*
 * В Spring State Machine 3.x / 4.x у метода preStateChange изменилась сигнатура —
 * в конце добавился пятый параметр StateMachine<S, E> rootStateMachine (корневая машина состояний).
 * Кроме того, в Spring Data JPA 3.x метод beerOrderRepository.getOne(...) помечен
 * как устаревший (@Deprecated) — его лучше сразу заменить на getReferenceById(...)
 * (или findById(...)).
 */

/*
 * BeerOrderStateChangeInterceptor — это перехватчик машины состояний, который перед
 * каждой сменой статуса автоматически достаёт нужный заказ из базы данных по ID из
 * заголовка сообщения, обновляет его поле orderStatus и сразу сохраняет изменение в БД
 * (saveAndFlush)
 *
 * Без общего перехватчика пришлось бы вручную прописывать три одинаковые строчки
 * (достать заказ из БД -> присвоить новый статус -> вызвать saveAndFlush)
 * в каждом из 12 переходов в BeerOrderStateMachineConfig (и даже создавать отдельные
 * классы Action для тех переходов, где сейчас вообще никаких действий нет, например
 * при переходе в VALIDATED или PICKED_UP)
 */

package guru.sfg.beer.order.service.sm;

import guru.sfg.beer.order.service.domain.BeerOrder;
import guru.sfg.beer.order.service.domain.BeerOrderEventEnum;
import guru.sfg.beer.order.service.domain.BeerOrderStatusEnum;
import guru.sfg.beer.order.service.repositories.BeerOrderRepository;
import guru.sfg.beer.order.service.services.BeerOrderManagerImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.statemachine.StateMachine;
import org.springframework.statemachine.state.State;
import org.springframework.statemachine.support.StateMachineInterceptorAdapter;
import org.springframework.statemachine.transition.Transition;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Created by jt on 11/30/19.
 */
@Slf4j
@Component
@RequiredArgsConstructor
// Перехватчик, реагирующий на события смены состояния внутри Spring State Machine
public class BeerOrderStateChangeInterceptor extends StateMachineInterceptorAdapter<BeerOrderStatusEnum, BeerOrderEventEnum> {

    // Репозиторий для обновления статуса заказа в базе данных
    private final BeerOrderRepository beerOrderRepository;

    // Выполняет метод внутри транзакции БД
    @Transactional
    @Override
    // Срабатывает автоматически перед каждым переходом машины в новое состояние (state)
    public void preStateChange(State<BeerOrderStatusEnum, BeerOrderEventEnum> state,
                               Message<BeerOrderEventEnum> message,
                               Transition<BeerOrderStatusEnum, BeerOrderEventEnum> transition,
                               StateMachine<BeerOrderStatusEnum, BeerOrderEventEnum> stateMachine,
                               StateMachine<BeerOrderStatusEnum, BeerOrderEventEnum> rootStateMachine) {
        // Пишет отладочное сообщение в лог о начале смены статуса
        log.debug("Pre-State Change");

        // Проверяет, что переданное сообщение не null
        Optional.ofNullable(message)
                // Извлекает из заголовков сообщения строковый ID заказа (по ключу ORDER_ID_HEADER)
                .flatMap(msg -> Optional.ofNullable((String) msg.getHeaders().getOrDefault(BeerOrderManagerImpl.ORDER_ID_HEADER, " ")))
                // Если ID заказа найден — выполняет сохранение нового статуса
                .ifPresent(orderId -> {
                    // Логирует ID заказа и новый статус (state.getId()), в который он переходит
                    log.debug("Saving state for order id: " + orderId + " Status: " + state.getId());

                    // Получает ссылку на сущность заказа из БД по его UUID
                    BeerOrder beerOrder = beerOrderRepository.getReferenceById(UUID.fromString(orderId));
                    // Присваивает заказу новый статус
                    /*
                     * В библиотеке Spring State Machine объект State — это обёртка над
                     * состоянием, а его идентификатор (state.getId()) как раз и является
                     * тем самым значением из нашего перечисления BeerOrderStatusEnum
                     * (например, VALIDATED или ALLOCATED), которое мы указали первым
                     * параметром в дженериках State<BeerOrderStatusEnum, BeerOrderEventEnum>
                     */
                    beerOrder.setOrderStatus(state.getId());
                    // Немедленно записывает обновлённый статус в базу данных
                    beerOrderRepository.saveAndFlush(beerOrder);
                });
    }
}
