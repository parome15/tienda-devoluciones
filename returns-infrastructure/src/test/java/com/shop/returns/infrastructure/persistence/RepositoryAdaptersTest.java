package com.shop.returns.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Adapters de MongoDB: traducen entre el port (dominio) y el repositorio de Spring Data. */
@ExtendWith(MockitoExtension.class)
class RepositoryAdaptersTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    @Mock
    OrderMongoRepository orderMongoRepository;
    @Mock
    ReturnMongoRepository returnMongoRepository;
    @Spy
    ValueObjectMapperImpl valueObjectMapper;
    @InjectMocks
    OrderDocumentMapperImpl orderMapper;
    @InjectMocks
    ReturnDocumentMapperImpl returnMapper;

    OrderRepositoryAdapter orderAdapter;
    ReturnRepositoryAdapter returnAdapter;

    @BeforeEach
    void setUp() {
        orderAdapter = new OrderRepositoryAdapter(orderMongoRepository, orderMapper);
        returnAdapter = new ReturnRepositoryAdapter(returnMongoRepository, returnMapper);
    }

    /** Una devolución rechazada necesita motivo (invariante de la etapa 2); las demás, ninguno. */
    private static ReturnRequest returnRequest(ReturnStatus status) {
        return new ReturnRequest(ReturnId.newId(), new OrderId("order-1"),
                List.of(new ReturnLine(new ProductId("sku-tshirt-m"), 1, ReturnReason.DAMAGED)),
                status, Money.euros("9.99"), status == ReturnStatus.REJECTED ? "Producto usado" : null, null, NOW, null);
    }

    @Test
    void finds_order_by_id() {
        Order order = DocumentMappersTest.order(OrderStatus.DELIVERED, NOW);
        // El documento se prepara fuera de given(): llamar al @Spy dentro deja el stubbing a medias
        OrderDocument document = orderMapper.toDocument(order);
        given(orderMongoRepository.findById("order-1")).willReturn(Mono.just(document));

        StepVerifier.create(orderAdapter.findById(new OrderId("order-1")))
                .expectNext(order)
                .verifyComplete();
    }

    @Test
    void missing_order_is_an_empty_mono() {
        given(orderMongoRepository.findById("order-x")).willReturn(Mono.empty());

        StepVerifier.create(orderAdapter.findById(new OrderId("order-x")))
                .verifyComplete();
    }

    @Test
    void saving_an_order_returns_what_mongo_stored() {
        Order order = DocumentMappersTest.order(OrderStatus.CREATED, null);
        given(orderMongoRepository.save(any())).willAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(orderAdapter.save(order))
                .expectNext(order)
                .verifyComplete();
    }

    @Test
    void saving_a_return_returns_the_stored_version() {
        ReturnRequest request = returnRequest(ReturnStatus.REQUESTED);
        given(returnMongoRepository.save(any())).willAnswer(invocation -> {
            ReturnDocument doc = invocation.getArgument(0);
            return Mono.just(new ReturnDocument(doc.id(), doc.orderId(), doc.lines(), doc.status(),
                    doc.refundAmount(), doc.rejectionReason(), doc.refund(), doc.requestedAt(), 0L));
        });

        StepVerifier.create(returnAdapter.save(request))
                .assertNext(saved -> {
                    assertThat(saved.id()).isEqualTo(request.id());
                    assertThat(saved.version()).isZero();
                })
                .verifyComplete();
    }

    @Test
    void finds_returns_of_an_order_in_any_status() {
        ReturnRequest requested = returnRequest(ReturnStatus.REQUESTED);
        ReturnRequest rejected = returnRequest(ReturnStatus.REJECTED);
        ReturnDocument requestedDocument = returnMapper.toDocument(requested);
        ReturnDocument rejectedDocument = returnMapper.toDocument(rejected);
        given(returnMongoRepository.findByOrderId("order-1")).willReturn(Flux.just(requestedDocument, rejectedDocument));

        StepVerifier.create(returnAdapter.findByOrderId(new OrderId("order-1")))
                .expectNext(requested, rejected)
                .verifyComplete();

        then(returnMongoRepository).should().findByOrderId("order-1");
    }

    // --- etapa 2: lado de comandos ---

    @Test
    void finds_return_by_id() {
        ReturnRequest stored = returnRequest(ReturnStatus.REJECTED);
        ReturnDocument document = returnMapper.toDocument(stored);
        given(returnMongoRepository.findById(stored.id().toString())).willReturn(Mono.just(document));

        StepVerifier.create(returnAdapter.findById(stored.id()))
                .expectNext(stored)
                .verifyComplete();
    }

    @Test
    void missing_return_is_an_empty_mono() {
        ReturnId id = ReturnId.newId();
        given(returnMongoRepository.findById(id.toString())).willReturn(Mono.empty());

        StepVerifier.create(returnAdapter.findById(id))
                .verifyComplete();
    }

    @Test
    void version_conflict_on_save_is_translated_keeping_the_cause() {
        ReturnRequest request = returnRequest(ReturnStatus.APPROVED);
        OptimisticLockingFailureException original = new OptimisticLockingFailureException("versión 0 ya no es la guardada");
        given(returnMongoRepository.save(any())).willReturn(Mono.error(original));

        StepVerifier.create(returnAdapter.save(request))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ConcurrentReturnUpdateException.class, ex -> {
                            assertThat(ex.returnId()).isEqualTo(request.id());
                            assertThat(ex.getCause()).isSameAs(original);
                            assertThat(ex.getMessage()).contains(request.id().toString());
                        }))
                .verify();
    }

    @Test
    void other_persistence_errors_on_save_are_not_translated() {
        ReturnRequest request = returnRequest(ReturnStatus.APPROVED);
        DataAccessResourceFailureException original = new DataAccessResourceFailureException("MongoDB no responde");
        given(returnMongoRepository.save(any())).willReturn(Mono.error(original));

        StepVerifier.create(returnAdapter.save(request))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(original))
                .verify();
    }

    // --- etapa 2: lado de lectura ---

    @Test
    void query_adapter_finds_return_by_id() {
        ReturnQueryAdapter queryAdapter = new ReturnQueryAdapter(returnMongoRepository, returnMapper);
        ReturnRequest stored = returnRequest(ReturnStatus.REQUESTED);
        ReturnDocument document = returnMapper.toDocument(stored);
        given(returnMongoRepository.findById(stored.id().toString())).willReturn(Mono.just(document));

        StepVerifier.create(queryAdapter.findById(stored.id()))
                .expectNext(stored)
                .verifyComplete();
    }

    @Test
    void query_adapter_missing_return_is_an_empty_mono() {
        ReturnQueryAdapter queryAdapter = new ReturnQueryAdapter(returnMongoRepository, returnMapper);
        ReturnId id = ReturnId.newId();
        given(returnMongoRepository.findById(id.toString())).willReturn(Mono.empty());

        StepVerifier.create(queryAdapter.findById(id))
                .verifyComplete();
    }

    /** La ordenación la hace MongoDB: el adapter usa el método ordenado y respeta el orden que recibe. */
    @Test
    void query_adapter_lists_returns_of_an_order_with_the_sorted_query() {
        ReturnQueryAdapter queryAdapter = new ReturnQueryAdapter(returnMongoRepository, returnMapper);
        ReturnRequest first = returnRequest(ReturnStatus.REJECTED);
        ReturnRequest second = returnRequest(ReturnStatus.REQUESTED);
        ReturnDocument firstDocument = returnMapper.toDocument(first);
        ReturnDocument secondDocument = returnMapper.toDocument(second);
        given(returnMongoRepository.findByOrderIdOrderByRequestedAtAscIdAsc("order-1"))
                .willReturn(Flux.just(firstDocument, secondDocument));

        StepVerifier.create(queryAdapter.findByOrderId(new OrderId("order-1")))
                .expectNext(first, second)
                .verifyComplete();

        then(returnMongoRepository).should().findByOrderIdOrderByRequestedAtAscIdAsc("order-1");
        then(returnMongoRepository).should(never()).findByOrderId(any());
    }

    @Test
    void query_adapter_order_without_returns_is_an_empty_flux() {
        ReturnQueryAdapter queryAdapter = new ReturnQueryAdapter(returnMongoRepository, returnMapper);
        given(returnMongoRepository.findByOrderIdOrderByRequestedAtAscIdAsc("order-x")).willReturn(Flux.empty());

        StepVerifier.create(queryAdapter.findByOrderId(new OrderId("order-x")))
                .verifyComplete();
    }
}
