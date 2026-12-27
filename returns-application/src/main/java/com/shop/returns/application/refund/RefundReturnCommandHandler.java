package com.shop.returns.application.refund;

import com.shop.returns.application.refund.step.CheckApprovedStep;
import com.shop.returns.application.refund.step.ExecuteRefundStep;
import com.shop.returns.application.refund.step.MarkRefundedStep;
import com.shop.returns.application.refund.step.PublishReturnRefundedStep;
import com.shop.returns.application.refund.step.RefundStep;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.OrderRepositoryPort;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.util.List;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Caso de uso "reembolsar una devolución":
 * <ol>
 *   <li>carga la devolución (si no existe, {@link ReturnNotFoundException}: F1) y su pedido (si no
 *       está, es un fallo interno de los datos: {@link IllegalStateException}, un 500);</li>
 *   <li>pasa un {@link RefundContext} por el <b>pipeline</b> de pasos, en este orden fijo:
 *       {@link CheckApprovedStep} → {@link ExecuteRefundStep} → {@link MarkRefundedStep} →
 *       {@link PublishReturnRefundedStep}. Si un paso falla, los siguientes no se ejecutan;</li>
 *   <li>devuelve un {@link ReturnView}.</li>
 * </ol>
 *
 * <p>La lista de pasos la monta este constructor a mano, no se deduce de anotaciones: el orden
 * es parte de la regla (comprobar el estado <b>antes</b> de tocar el dinero) y así se ve en un sitio.
 */
@Service
public class RefundReturnCommandHandler {

    private final ReturnRepositoryPort returnRepository;
    private final OrderRepositoryPort orderRepository;
    private final List<RefundStep> steps;

    public RefundReturnCommandHandler(
            ReturnRepositoryPort returnRepository,
            OrderRepositoryPort orderRepository,
            CheckApprovedStep checkApproved,
            ExecuteRefundStep executeRefund,
            MarkRefundedStep markRefunded,
            PublishReturnRefundedStep publishReturnRefunded) {
        this.returnRepository = returnRepository;
        this.orderRepository = orderRepository;
        this.steps = List.of(checkApproved, executeRefund, markRefunded, publishReturnRefunded);
    }

    public Mono<ReturnView> handle(RefundReturnCommand command) {
        return returnRepository.findById(command.returnId())
                .switchIfEmpty(Mono.error(() -> new ReturnNotFoundException(command.returnId())))
                .flatMap(this::startContext)
                .flatMap(this::runPipeline)
                .map(context -> ReturnView.from(context.returnRequest()));
    }

    private Mono<RefundContext> startContext(ReturnRequest returnRequest) {
        return orderRepository.findById(returnRequest.orderId())
                .switchIfEmpty(Mono.error(() -> new IllegalStateException(
                        "No existe el pedido %s de la devolución %s".formatted(
                                returnRequest.orderId(), returnRequest.id()))))
                .map(order -> RefundContext.start(returnRequest, order));
    }

    /** Pipeline: cada paso recibe el contexto que ha devuelto el anterior. */
    private Mono<RefundContext> runPipeline(RefundContext initial) {
        Mono<RefundContext> pipeline = Mono.just(initial);
        for (RefundStep step : steps) {
            pipeline = pipeline.flatMap(step::apply);
        }
        return pipeline;
    }
}
