package com.shop.returns.api.grpc;

import io.grpc.stub.ServerCallStreamObserver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code StreamObserver} de prueba: apunta lo que le llama el servicio ({@code onNext},
 * {@code onError}, {@code onCompleted}) y deja simular que el cliente cancela.
 *
 * <p>Es un {@link ServerCallStreamObserver}, como el que da gRPC al servidor, para que el servicio
 * pueda registrar su manejador de cancelación. Con {@link #cancelledBeforeHandler()} el manejador se
 * ejecuta en cuanto se registra: simula una cancelación que llega antes de la suscripción.
 */
final class RecordingStreamObserver<T> extends ServerCallStreamObserver<T> {

    final List<T> values = Collections.synchronizedList(new ArrayList<>());
    final List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
    volatile int completions;
    private volatile Runnable onCancel;
    private volatile boolean cancelled;

    static <T> RecordingStreamObserver<T> cancelledBeforeHandler() {
        RecordingStreamObserver<T> observer = new RecordingStreamObserver<>();
        observer.cancelled = true;
        return observer;
    }

    /** Lo que hace gRPC cuando el cliente cancela o vence su deadline. */
    void cancelByClient() {
        cancelled = true;
        if (onCancel != null) {
            onCancel.run();
        }
    }

    boolean hasCancelHandler() {
        return onCancel != null;
    }

    @Override
    public void onNext(T value) {
        values.add(value);
    }

    @Override
    public void onError(Throwable error) {
        errors.add(error);
    }

    @Override
    public void onCompleted() {
        completions++;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setOnCancelHandler(Runnable onCancelHandler) {
        this.onCancel = onCancelHandler;
        if (cancelled) {
            onCancelHandler.run();
        }
    }

    @Override
    public void setCompression(String compression) {
    }

    @Override
    public boolean isReady() {
        return true;
    }

    @Override
    public void setOnReadyHandler(Runnable onReadyHandler) {
    }

    @Override
    public void request(int count) {
    }

    @Override
    public void setMessageCompression(boolean enable) {
    }

    @Override
    public void disableAutoInboundFlowControl() {
    }
}
