/*
 *  Copyright 2019 the original author or authors.
 *
 * This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

/*
 * Это фасад для веб-контроллера, который принимает клиентские запросы
 * (создать заказ, посмотреть список, найти заказ или забрать его), проверяет
 * права клиента и передаёт управление машиной состояний в BeerOrderManager
 */

package guru.sfg.beer.order.service.services;

import guru.sfg.beer.order.service.domain.BeerOrder;
import guru.sfg.beer.order.service.domain.BeerOrderStatusEnum;
import guru.sfg.beer.order.service.domain.Customer;
import guru.sfg.beer.order.service.repositories.BeerOrderRepository;
import guru.sfg.beer.order.service.repositories.CustomerRepository;
import guru.sfg.beer.order.service.web.mappers.BeerOrderMapper;
import guru.sfg.brewery.model.BeerOrderDto;
import guru.sfg.brewery.model.BeerOrderPagedList;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class BeerOrderServiceImpl implements BeerOrderService {

    private final BeerOrderRepository beerOrderRepository;
    private final CustomerRepository customerRepository;
    private final BeerOrderMapper beerOrderMapper;
    private final BeerOrderManager beerOrderManager;

    @Override
    public BeerOrderPagedList listOrders(UUID customerId, Pageable pageable) {
        // Ищет клиента в БД по его ID
        Optional<Customer> customerOptional = customerRepository.findById(customerId);

        // Если клиент существует
        if (customerOptional.isPresent()) {
            // Запрашивает из БД страницу заказов этого клиента согласно параметрам пагинации
            Page<BeerOrder> beerOrderPage =
                    beerOrderRepository.findAllByCustomer(customerOptional.get(), pageable);

            // Собирает и возвращает обёртку со списком DTO-заказов и метаданными страницы
            return new BeerOrderPagedList(beerOrderPage
                    .stream() // Превращает страницу в поток сущностей
                    .map(beerOrderMapper::beerOrderToDto) // Конвертирует каждую сущность в DTO
                    .collect(Collectors.toList()), PageRequest.of( // Передаёт номер текущей страницы...
                    beerOrderPage.getPageable().getPageNumber(), // ...извлечённый из результата
                    beerOrderPage.getPageable().getPageSize()), // ...размер страницы
                    beerOrderPage.getTotalElements()); // ...и общее число заказов в БД
        } else {
            // Если клиент не найден — возвращает null
            return null;
        }
    }

    @Transactional
    @Override
    public BeerOrderDto placeOrder(UUID customerId, BeerOrderDto beerOrderDto) {
        // Ищет клиента в БД по ID
        Optional<Customer> customerOptional = customerRepository.findById(customerId);

        // Если клиент найден
        if (customerOptional.isPresent()) {
            // Конвертирует входящий DTO в JPA-сущность заказа
            BeerOrder beerOrder = beerOrderMapper.dtoToBeerOrder(beerOrderDto);
            // Сбрасывает ID, чтобы гарантированно создать новый заказ в БД
            beerOrder.setId(null); //should not be set by outside client
            // Привязывает найденного клиента к заказу
            beerOrder.setCustomer(customerOptional.get());
            // Задаёт начальный статус NEW
            beerOrder.setOrderStatus(BeerOrderStatusEnum.NEW);

            // Проставляет обратную ссылку на этот заказ в каждой его строке (для JPA-связи)
            beerOrder.getBeerOrderLines().forEach(line -> line.setBeerOrder(beerOrder));

            // Передаёт заказ в менеджер, который сохранит его и запустит проверку через машину состояний
            BeerOrder savedBeerOrder = beerOrderManager.newBeerOrder(beerOrder);

            // Логирует ID сохранённого заказа
            log.debug("Saved Beer Order: " + beerOrder.getId());

            // Возвращает сохранённый заказ, преобразованный обратно в DTO
            return beerOrderMapper.beerOrderToDto(savedBeerOrder);
        }
        // Выбрасывает исключение, если клиент с таким ID не найден
        //todo add exception type
        throw new RuntimeException("Customer Not Found");
    }

    @Override
    public BeerOrderDto getOrderById(UUID customerId, UUID orderId) {
        return beerOrderMapper.beerOrderToDto(getOrder(customerId, orderId));
    }

    @Override
    public void pickupOrder(UUID customerId, UUID orderId) {
        // Передаёт команду в менеджер, чтобы перевести заказ в финальный статус PICKED_UP (выдан клиенту)
        beerOrderManager.beerOrderPickedUp(orderId);
    }

    private BeerOrder getOrder(UUID customerId, UUID orderId){
        // Ищет клиента в БД по его ID
        Optional<Customer> customerOptional = customerRepository.findById(customerId);

        // Если клиент существует
        if(customerOptional.isPresent()){
            // Ищет сам заказ в БД по его ID
            Optional<BeerOrder> beerOrderOptional = beerOrderRepository.findById(orderId);

            // Если заказ найден
            if(beerOrderOptional.isPresent()){
                // Извлекает объект заказа из Optional
                BeerOrder beerOrder = beerOrderOptional.get();

                // Проверяет, принадлежит ли этот заказ именно этому клиенту (защита от просмотра чужих заказов)
                // fall to exception if customer id's do not match - order not for customer
                if(beerOrder.getCustomer().getId().equals(customerId)){
                    // Возвращает найденный заказ
                    return beerOrder;
                }
            }
            // Если заказ не найден или принадлежит другому клиенту — выбрасывает исключение
            throw new RuntimeException("Beer Order Not Found");
        }
        // Если клиент с таким ID не найден в БД — выбрасывает исключение
        throw new RuntimeException("Customer Not Found");
    }
}
