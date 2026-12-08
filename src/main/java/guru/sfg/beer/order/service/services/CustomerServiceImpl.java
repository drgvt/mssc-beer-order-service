package guru.sfg.beer.order.service.services;

import guru.sfg.beer.order.service.domain.Customer;
import guru.sfg.beer.order.service.repositories.CustomerRepository;
import guru.sfg.beer.order.service.web.mappers.CustomerMapper;
import guru.sfg.brewery.model.CustomerPagedList;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.stream.Collectors;

/**
 * Created by jt on 3/7/20.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerServiceImpl implements CustomerService {

    private final CustomerRepository customerRepository;
    private final CustomerMapper customerMapper;

    @Override
    public CustomerPagedList listCustomers(Pageable pageable) {

        // Запрашивает из БД страницу клиентов согласно параметрам пагинации
        Page<Customer> customerPage = customerRepository.findAll(pageable);

        // Собирает и возвращает обёртку со списком DTO-клиентов и метаданными страницы
        return new CustomerPagedList(customerPage
                .stream() // Превращает страницу в поток сущностей
                .map(customerMapper::customerToDto) // Конвертирует каждого клиента в DTO
                .collect(Collectors.toList()), // Собирает DTO в список
                PageRequest.of(customerPage.getPageable().getPageNumber(), // Передаёт номер текущей страницы
                        customerPage.getPageable().getPageSize()), // Передаёт размер страницы
                customerPage.getTotalElements()); // Передаёт общее количество клиентов в БД
    }
}
