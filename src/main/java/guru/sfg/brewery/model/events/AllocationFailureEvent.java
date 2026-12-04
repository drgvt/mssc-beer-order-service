/*
 * Этот DTO-класс представляет собой JMS-сообщение с уведомлением о сбое резервирования
 * (хранящее только orderId), которое beer-order-service отправляет в очередь
 * allocation-failure, когда от склада приходит ответ с флагом allocationError = true.
 */

package guru.sfg.brewery.model.events;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * Created by jt on 2/26/20.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AllocationFailureEvent {
    private UUID orderId;
}
